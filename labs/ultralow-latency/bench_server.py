#!/usr/bin/env python3
"""HTTP controller: A stays clean; identical local HTTP clients measure each host."""
import csv
import datetime
import gzip
import hashlib
import http.server
import json
import os
import random
import re
import shlex
import statistics
import subprocess
import threading
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path
from urllib.parse import urlparse, urlencode

from bench_stats import analyze
from report_view import campaign_view
from paper_broker import PaperBroker
from scenario_state import validate_scenario, MODES
from datadog_export import DatadogExporter
from experiment_design import PROTOCOL, balanced_plan, design_summary

ROOT = Path(__file__).resolve().parent
CONFIG = json.loads(Path(os.environ.get('BENCH_CONFIG', '/etc/dogbank-lab/config.json')).read_text())
DUAL = bool(CONFIG.get('hosts'))
if DUAL:
    MODES = ('control', 'ebpf', 'sdk', 'async-metrics', 'agent', 'internal-timers', 'sdk-runtime')
    PROTOCOL = 'dual-host-local-http-v3'
CURRENT_HOST = 'treatment'

def runtime_mode(mode):
    return 'control' if mode == 'control-b' else mode

def select_host(mode):
    global CURRENT_HOST
    if DUAL:
        CURRENT_HOST = 'control' if mode == 'control' else 'treatment'
        CONFIG['sut_ip'] = CONFIG['hosts'][CURRENT_HOST]['private_ip']
        if 'BROKER' in globals():
            BROKER.sut_ip = CONFIG['sut_ip']

def verified(mode, status, observed):
    result = validate_scenario(runtime_mode(mode), status, observed, CONFIG['kernel'], EXPECTED_ENGINE)
    result.update(mode=mode, host_role=CURRENT_HOST if DUAL else 'sut')
    return result
S3 = None
EC2 = None
if CONFIG.get('bucket'):
    import boto3
    S3 = boto3.client('s3', region_name=CONFIG['public']['region'])
    EC2 = boto3.client('ec2', region_name=CONFIG['public']['region'])
RESULTS = Path(CONFIG.get('results', '/var/lib/dogbank-lab/results'))
WEB = Path(CONFIG.get('web', '/opt/dogbank/instrumented/docker/dogbank-frontend/build'))
RESULTS.mkdir(parents=True, exist_ok=True)
if S3:
    pages = S3.get_paginator('list_objects_v2').paginate(Bucket=CONFIG['bucket'], Prefix='campaigns/')
    for page in pages:
        for item in page.get('Contents', []):
            match = re.fullmatch(r'campaigns/([a-f0-9]{12})/report.json', item['Key'])
            if match:
                folder = RESULTS / match[1]
                folder.mkdir(exist_ok=True)
                if not (folder / 'report.json').exists():
                    S3.download_file(CONFIG['bucket'], item['Key'], str(folder / 'report.json'))
LOCK = threading.RLock()
EXPECTED_ENGINE = {'name': 'exchange-core', 'version': '0.5.3'}
EXPORTER = DatadogExporter(CONFIG['datadog_env']) if CONFIG.get('datadog_env') else None
ACTIVE = None
SWITCHING_TO = None
VERIFIED_STATE = None
JOBS = {}
try:
    with urllib.request.urlopen(f'http://{CONFIG["sut_ip"]}:8091/api/latency/status', timeout=8) as response:
        CURRENT_MODE = json.load(response)['mode']
    if CURRENT_MODE not in MODES:
        CURRENT_MODE = 'unknown'
except Exception:
    CURRENT_MODE = 'unknown'
for path in RESULTS.glob('*/report.json'):
    try:
        item = json.loads(path.read_text())
        if item['status'] in ('running', 'queued'):
            item.update(status='interrupted', error='Runner restarted before the campaign completed.')
        JOBS[item['id']] = item
    except (OSError, ValueError, KeyError):
        pass

BROKER = PaperBroker(RESULTS.parent, CONFIG['sut_ip'], LOCK, lambda: ACTIVE,
                     s3=S3, bucket=CONFIG.get('bucket'), current_mode=lambda: CURRENT_MODE)


def write_job(job):
    folder = RESULTS / job['id']
    folder.mkdir(exist_ok=True)
    temporary = folder / 'report.tmp'
    temporary.write_text(json.dumps(job, indent=2))
    temporary.replace(folder / 'report.json')
    if S3:
        S3.upload_file(str(folder / 'report.json'), CONFIG['bucket'], f'campaigns/{job["id"]}/report.json')


def spot_interruption():
    if not EC2:
        return None
    requests = EC2.describe_spot_instance_requests(SpotInstanceRequestIds=CONFIG['spot_request_ids'])['SpotInstanceRequests']
    for item in requests:
        code = item['Status']['Code']
        if item['State'] != 'active' or any(token in code for token in ('termination', 'terminated', 'stop', 'canceled')):
            return code
    return None


def remote_args(command):
    if DUAL and CURRENT_HOST == 'treatment':
        return ['bash', '-lc', command]
    return ['ssh', '-o', 'BatchMode=yes', '-o', 'ConnectTimeout=10',
            '-o', 'StrictHostKeyChecking=yes', '-o', f'UserKnownHostsFile={CONFIG["known_hosts"]}',
            '-i', CONFIG['ssh_key'], f'ubuntu@{CONFIG["sut_ip"]}', command]

def remote(command, timeout=180):
    response = subprocess.run(remote_args(command), text=True, capture_output=True, timeout=timeout)
    if response.returncode:
        raise RuntimeError('SUT command failed: ' + response.stderr[-1800:] + response.stdout[-1800:])
    return response.stdout


def get(path):
    with urllib.request.urlopen(f'http://{CONFIG["sut_ip"]}:8091{path}', timeout=8) as response:
        return json.load(response)


def inventory():
    command = "sudo python3 - <<'PY'\nimport subprocess,json\n"
    command += "p=json.loads(subprocess.check_output(['bpftool','-j','prog','show']))\n"
    command += "containers=subprocess.check_output(['podman','ps','--format','{{.Names}}'],text=True).splitlines()\n"
    command += "processes=[p.strip() for p in subprocess.check_output(['ps','-eo','comm='],text=True).splitlines() if p.strip() in ('agent','trace-agent','process-agent','system-probe','security-agent')]\n"
    command += "print(json.dumps({'programs':p,'agent_running':'dogbank-latency-datadog' in containers,'agent_processes':processes,'kernel':subprocess.check_output(['uname','-r'],text=True).strip(),'cpu_stat':open('/proc/stat').readline().strip(),'application_image':subprocess.check_output(['podman','inspect','dogbank-latency-investment','--format','{{.Image}}'],text=True).strip()}))\nPY"
    return json.loads(remote(command))


def agent_status():
    # Preserve runtime counters, not Agent configuration or credential fields.
    raw = remote('sudo podman exec dogbank-latency-datadog agent status --json', timeout=40)
    data = json.loads(raw)
    def counters(value):
        if isinstance(value, dict):
            return {key: counters(child) for key, child in value.items()
                    if not any(token in key.lower() for token in ('config', 'apikey', 'api_key', 'token', 'endpoint', 'cmdline', 'memstats'))}
        if isinstance(value, list):
            return [counters(child) for child in value]
        return value
    return {key: counters(value) for key, value in data.items()
            if any(token in key.lower() for token in ('traceagent', 'apmstats', 'dogstatsd', 'forwarder', 'usm', 'systemprobe'))}


def metric_values(data, name):
    return data.get('metrics', {}).get(name, {}).get('values', {})


def dashboard_link():
    base = CONFIG.get('datadog_dashboard_url')
    campaigns = [job for job in JOBS.values()
                 if job.get('protocol') == PROTOCOL and job.get('engine') == EXPECTED_ENGINE and job.get('workload') == 'trade'
                 and job.get('datadog_summary') and job.get('status') == 'completed']
    if not base or not campaigns:
        return base
    job = max(campaigns, key=lambda item: item['created_at'])
    def milliseconds(value):
        return int(datetime.datetime.strptime(value, '%Y-%m-%dT%H:%M:%SZ').replace(
            tzinfo=datetime.timezone.utc).timestamp() * 1000)
    end = milliseconds(job['finished_at']) if job.get('finished_at') else int(time.time() * 1000)
    return base.split('?', 1)[0] + '?' + urlencode({
        'tpl_var_study_id[0]': job['id'], 'from_ts': milliseconds(job['created_at']) - 30000,
        'to_ts': end + 60000, 'live': 'false'})


def run_campaign(job):
    global ACTIVE, CURRENT_MODE, VERIFIED_STATE
    folder = RESULTS / job['id']
    try:
        job['status'] = 'running'
        write_job(job)
        for sequence, planned in enumerate(job['plan'], 1):
            interruption = spot_interruption()
            if interruption:
                raise RuntimeError('Spot interruption: ' + interruption)
            mode, block = planned['mode'], planned['block']
            select_host(mode)
            job['progress'] = f'Rodada {sequence}/{len(job["plan"])}: preparando {mode}'
            write_job(job)
            CURRENT_MODE = 'unknown'
            VERIFIED_STATE = None
            identifier = f'{sequence:03d}-{mode}'
            remote(f'sudo LAB_STUDY_ID={job["id"]} LAB_RUN_ID={identifier} {shlex.quote(CONFIG["lab_dir"] + "/strict-host.sh")} {runtime_mode(mode)} up', timeout=240)
            before = inventory()
            if job.get('application_image') and job['application_image'] != before['application_image']:
                raise RuntimeError('Application image changed between rounds')
            job['application_image'] = before['application_image']
            status = get('/api/latency/status')
            VERIFIED_STATE = verified(mode, status, before)
            CURRENT_MODE = mode
            initial_agent = agent_status() if before['agent_running'] else None
            if mode == 'ebpf':
                usm = initial_agent.get('systemProbeStats', {}).get('network_tracer', {}).get('universal_service_monitoring', {})
                if usm.get('state') != 'Running':
                    raise RuntimeError('USM is not Running before the timed workload')
            environment = dict(os.environ, BASE_URL=f'http://{CONFIG["sut_ip"]}:8091',
                               RATE=str(job['rate']), WARMUP_SECONDS=str(job['warmup_seconds']),
                               DURATION_SECONDS=str(job['duration_seconds']), PREALLOCATED_VUS='50', MAX_VUS='50',
                               RESULTS_DIR=str(folder), RUN_ID=identifier, STUDY_MODE=mode, WORKLOAD=job['workload'],
                               INTERNAL_TIMINGS=str(mode == 'internal-timers').lower())
            job['progress'] = f'Rodada {sequence}/{len(job["plan"])}: aquecimento e medição de {mode}'
            write_job(job)
            raw_path = folder / f'{identifier}.raw.json.gz'
            command = ['k6', 'run', '--quiet', '--out', f'json={raw_path}', str(ROOT / 'load.js')]
            if DUAL:
                scratch = f'/dev/shm/dogbank-bench/{job["id"]}'
                remote(f'mkdir -p {scratch}')
                local_env = {key: environment[key] for key in ('RATE','WARMUP_SECONDS','DURATION_SECONDS','PREALLOCATED_VUS','MAX_VUS','RUN_ID','STUDY_MODE','WORKLOAD','INTERNAL_TIMINGS')}
                local_env.update(BASE_URL='http://127.0.0.1:8091', RESULTS_DIR=scratch)
                exports = ' '.join(f'{key}={shlex.quote(value)}' for key,value in local_env.items())
                command = remote_args(f'env {exports} k6 run --quiet --out json={scratch}/{raw_path.name} {CONFIG["lab_dir"]}/load.js')
            with (folder / f'{identifier}.log').open('w') as log:
                process = subprocess.Popen(command,
                                           env=environment, stdout=log, stderr=log)
                deadline = time.monotonic() + job['warmup_seconds'] + job['duration_seconds'] + 75
                try:
                    while process.poll() is None:
                        try:
                            process.wait(timeout=15)
                        except subprocess.TimeoutExpired:
                            interruption = spot_interruption()
                            if interruption:
                                raise RuntimeError('Spot interruption during measurement: ' + interruption)
                            if time.monotonic() > deadline:
                                raise RuntimeError('Load generator exceeded the configured timeout')
                finally:
                    if process.poll() is None:
                        process.terminate()
                        process.wait(timeout=10)
            if DUAL:
                # Transfer only after the timed process ends. Samples were buffered in tmpfs.
                for filename in (raw_path.name, identifier + '.json'):
                    data = subprocess.check_output(remote_args(f'cat {scratch}/{filename}'), timeout=60)
                    (folder / filename).write_bytes(data)
                remote(f'rm -rf {scratch}')
            after = inventory()
            final_status = get('/api/latency/status')
            # Application and Agent drain time is outside the measured workload.
            drain_started = time.monotonic()
            if mode == 'async-metrics':
                while time.monotonic() - drain_started < 10:
                    metrics = final_status['async_metrics']
                    if metrics['queue_depth'] == 0 and metrics['accepted'] == metrics['sent']:
                        break
                    time.sleep(.25)
                    final_status = get('/api/latency/status')
            summary = json.loads((folder / f'{identifier}.json').read_text())
            csv_name = f'{identifier}.csv.gz'
            latencies, engine_latencies, venue_latencies = [], [], []
            requests = {}
            metric_columns = {'operation_latency': 'latency_ms', 'engine_command_latency': 'engine_command_latency_ms', 'venue_latency': 'venue_latency_ms'}
            with gzip.open(raw_path, 'rt') as source:
                for line in source:
                    event = json.loads(line)
                    if event.get('type') == 'Point' and event.get('metric') in metric_columns:
                        point = event['data']
                        tags = point.get('tags', {})
                        record = requests.setdefault(tags['request_id'], {'time': point['time'], 'status': tags.get('status', ''), 'matched': tags.get('matched')})
                        record[metric_columns[event['metric']]] = point['value']
            measured_errors = 0
            with gzip.open(folder / csv_name, 'wt', newline='') as target:
                writer = csv.writer(target)
                writer.writerow(['request', 'request_id', 'time', 'mode', 'block', 'status', 'latency_ms', 'engine_command_latency_ms', 'venue_latency_ms'])
                for request_id, record in requests.items():
                    latencies.append(record['latency_ms'])
                    if record.get('engine_command_latency_ms') is not None: engine_latencies.append(record['engine_command_latency_ms'])
                    if record.get('venue_latency_ms') is not None: venue_latencies.append(record['venue_latency_ms'])
                    measured_errors += record['status'] != '201' or record['matched'] != 'true'
                    writer.writerow([len(latencies), request_id, record['time'], mode, block, record['status'], record['latency_ms'], record.get('engine_command_latency_ms', ''), record.get('venue_latency_ms', '')])
            reasons = []
            try:
                VERIFIED_STATE = verified(mode, final_status, after)
            except ValueError as failure:
                VERIFIED_STATE = None
                CURRENT_MODE = 'unknown'
                reasons.append(str(failure))
            executed = final_status['engine']['executions'] - status['engine']['executions']
            expected_executions = metric_values(summary, 'checks').get('passes', 0) + metric_values(summary, 'checks').get('fails', 0)
            if job['workload'] == 'trade' and executed != expected_executions:
                reasons.append('Engine execution count differs from submitted trade checks')
            if after['application_image'] != before['application_image']:
                reasons.append('Application image changed during the round')
            if process.returncode:
                reasons.append('k6 thresholds or execution failed')
            if not latencies:
                reasons.append('No measured requests')
            if mode == 'internal-timers' and job['workload'] == 'trade' and (len(engine_latencies) != len(latencies) or len(venue_latencies) != len(latencies)):
                reasons.append('Missing engine execution timings')
            if mode != 'internal-timers' and (engine_latencies or venue_latencies):
                reasons.append('Internal timers unexpectedly emitted data')
            if bool(after['programs']) != (mode == 'ebpf'):
                reasons.append('BPF state changed')
            if mode == 'async-metrics':
                telemetry = final_status['async_metrics']
                if (telemetry['dropped'] or telemetry['send_errors'] or telemetry['queue_depth']
                    or telemetry['accepted'] != expected_executions or telemetry['sent'] != telemetry['accepted']):
                    reasons.append('Async enqueue/send counts do not reconcile with executions after drain')
            row = {
                'id': identifier, 'mode': mode, 'block': block, 'position': planned['position'],
                'valid': not reasons, 'invalid_reasons': reasons,
                'engine_mean_ms': statistics.mean(engine_latencies) if engine_latencies else None,
                'venue_mean_ms': statistics.mean(venue_latencies) if venue_latencies else None,
                'engine_executions': executed, 'expected_executions': expected_executions,
                'measured_errors': measured_errors, 'p95_ms': metric_values(summary, 'operation_latency').get('p(95)'),
                'requests': len(latencies), 'mean_ms': statistics.mean(latencies) if latencies else None,
                'p99_ms': metric_values(summary, 'operation_latency').get('p(99)'),
                'errors': metric_values(summary, 'http_req_failed').get('rate', 0),
                'dropped_iterations': metric_values(summary, 'dropped_iterations').get('count', 0),
                'csv': csv_name, 'summary': identifier + '.json', 'before': before, 'after': after,
                'telemetry': final_status,
                'agent_before': initial_agent,
                'raw': raw_path.name,
                'measurement_source': 'local-k6-http-tmpfs' if DUAL else 'external-k6-http',
                'host_role': CURRENT_HOST if DUAL else 'sut',
                'instance_id': CONFIG['hosts'][CURRENT_HOST]['id'] if DUAL else None,
                'telemetry_delivery': {'activity_verified': mode in ('control', 'control-b', 'internal-timers'),
                                       'end_to_end_completeness_verified': False,
                                       'note': 'Agent activity and UDP send counters do not prove complete backend delivery.'},
            }
            start_cpu = [int(value) for value in before['cpu_stat'].split()[1:9]]
            end_cpu = [int(value) for value in after['cpu_stat'].split()[1:9]]
            elapsed_cpu = [end - start for start, end in zip(start_cpu, end_cpu)]
            row['host_steal_percent'] = 100 * elapsed_cpu[7] / max(sum(elapsed_cpu), 1)
            if before['agent_running']:
                try:
                    # Let periodic writers flush before observing counters; no claimed delivery guarantee.
                    time.sleep(15)
                    row['agent_counters'] = agent_status()
                    row['telemetry_delivery']['activity_verified'] = True
                    if mode == 'ebpf':
                        usm = row['agent_counters'].get('systemProbeStats', {}).get('network_tracer', {}).get('universal_service_monitoring', {})
                        if usm.get('state') != 'Running':
                            row['valid'] = False
                            row['invalid_reasons'].append('Agent did not confirm USM running')
                    if mode in ('sdk', 'sdk-runtime'):
                        apm = row['agent_counters'].get('apmStats', {})
                        receivers = apm.get('receiver', [])
                        # Receiver statistics are an interval view and can reset to [].
                        # The cumulative writer counter also proves successful tracing.
                        received = sum(item.get('TracesReceived', 0) for item in receivers)
                        written = apm.get('trace_writer', {}).get('Traces', 0)
                        if not max(received, written):
                            row['valid'] = False
                            row['invalid_reasons'].append('Agent did not confirm received SDK traces')
                except Exception as failure:
                    row['agent_status_error'] = str(failure)
                    row['valid'] = False
                    row['invalid_reasons'].append('Agent runtime status unavailable')
            if EXPORTER:
                try:
                    row['datadog_export'] = EXPORTER.publish_round(job, row, folder)
                except Exception as failure:
                    row['datadog_export'] = {'error': str(failure)}
                    job.setdefault('export_errors', []).append(str(failure))
            job['rounds'].append(row)
            job['analysis'] = analyze(job['rounds'], folder)
            if S3:
                for filename in (csv_name, identifier + '.json', raw_path.name):
                    S3.upload_file(str(folder / filename), CONFIG['bucket'], f'campaigns/{job["id"]}/{filename}')
            row['artifact_sha256'] = {filename: hashlib.sha256((folder / filename).read_bytes()).hexdigest()
                                      for filename in (csv_name, identifier + '.json', raw_path.name)}
            write_job(job)
        job['status'] = 'completed' if all(row['valid'] for row in job['rounds']) else 'completed_with_invalid_rounds'
        if EXPORTER:
            try:
                job['datadog_summary'] = EXPORTER.publish_summary(job)
            except Exception as failure:
                job.setdefault('export_errors', []).append(str(failure))
        job['progress'] = 'Campanha concluída'
    except Exception as failure:
        job.update(status='failed', error=str(failure), progress='Campanha interrompida; resultados incompletos')
    finally:
        job['finished_at'] = time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime())
        try:
            write_job(job)
        finally:
            with LOCK:
                ACTIVE = None


class Handler(http.server.BaseHTTPRequestHandler):
    def json_response(self, data, status=200):
        encoded = json.dumps(data).encode()
        self.send_response(status)
        self.send_header('Content-Type', 'application/json; charset=utf-8')
        self.send_header('Content-Length', str(len(encoded)))
        self.send_header('Cache-Control', 'no-store')
        self.send_header('X-Content-Type-Options', 'nosniff')
        self.end_headers()
        self.wfile.write(encoded)

    def do_GET(self):
        path = urlparse(self.path).path
        if path == '/broker-api/state':
            return self.json_response({**BROKER.snapshot(), 'backend_mode': CURRENT_MODE,
                                       'dashboard_url': dashboard_link(),
                                       'pilot_dashboard_url': CONFIG.get('datadog_pilot_url'),
                                       'scenario': VERIFIED_STATE, 'switching_to': SWITCHING_TO,
                                       'activity': 'switching' if ACTIVE == 'switching' else 'campaign' if ACTIVE else None,
                                       'campaign': {key: JOBS[ACTIVE].get(key) for key in ('id', 'progress', 'status')} if ACTIVE in JOBS else None})
        if path == '/broker-api/orders.csv':
            encoded = BROKER.orders_csv()
            self.send_response(200)
            self.send_header('Content-Type', 'text/csv; charset=utf-8')
            self.send_header('Content-Disposition', 'attachment; filename="dogbank-paper-orders.csv"')
            self.send_header('Content-Length', str(len(encoded)))
            self.end_headers()
            self.wfile.write(encoded)
            return
        if path == '/lab-api/state':
            jobs = []
            for original in sorted(JOBS.values(), key=lambda x: x['created_at'], reverse=True):
                if DUAL and original.get('protocol') != PROTOCOL:
                    continue  # Historical protocols keep their artifacts but are not relabeled as A/B.
                visible = campaign_view(original)
                compact = {key: value for key, value in visible.items() if key not in ('rounds', 'plan')}
                compact['rounds'] = [{key: value for key, value in row.items()
                                      if key not in ('before', 'after', 'agent_counters', 'agent_before')}
                                     for row in visible['rounds']]
                jobs.append(compact)
            return self.json_response({'active': ACTIVE, 'active_mode': CURRENT_MODE, 'jobs': jobs,
                                       'infrastructure': CONFIG['public'], 'modes': MODES,
                                       'scenario': VERIFIED_STATE, 'switching_to': SWITCHING_TO,
                                       'dashboard_url': dashboard_link(),
                                       'pilot_dashboard_url': CONFIG.get('datadog_pilot_url')})
        match = re.fullmatch(r'/lab-api/results/([a-f0-9]{12})/([a-zA-Z0-9_.-]+)', path)
        if match:
            if match[2] == 'summary.json' and match[1] in JOBS:
                return self.json_response(campaign_view(JOBS[match[1]]))
            target = RESULTS / match[1] / match[2]
            if not target.exists() and S3 and match[1] in JOBS and target.name.endswith(('.json', '.csv.gz', '.json.gz')):
                try:
                    S3.download_file(CONFIG['bucket'], f'campaigns/{match[1]}/{match[2]}', str(target))
                except Exception:
                    pass
            if not target.is_file() or not target.name.endswith(('.json', '.csv.gz', '.json.gz')):
                return self.json_response({'error': 'Result not found'}, 404)
            self.send_response(200)
            self.send_header('Content-Type', 'application/gzip' if target.suffix == '.gz' else 'application/json')
            self.send_header('Content-Disposition', f'attachment; filename="{target.name}"')
            self.send_header('Content-Length', str(target.stat().st_size))
            self.end_headers()
            with target.open('rb') as handle:
                while chunk := handle.read(65536):
                    self.wfile.write(chunk)
            return
        target = WEB / path.lstrip('/')
        if path == '/' or not target.is_file():
            target = WEB / 'index.html'
        if WEB not in target.resolve().parents or not target.is_file():
            return self.json_response({'error': 'UI not available'}, 404)
        import mimetypes
        content = target.read_bytes()
        self.send_response(200)
        self.send_header('Content-Type', mimetypes.guess_type(str(target))[0] or 'application/octet-stream')
        self.send_header('Content-Length', str(len(content)))
        self.end_headers()
        self.wfile.write(content)

    def do_POST(self):
        global ACTIVE, CURRENT_MODE, VERIFIED_STATE, SWITCHING_TO
        # Same-origin writes; security group restricts access to the operator.
        origin = self.headers.get('Origin')
        if origin and urlparse(origin).netloc != self.headers.get('Host'):
            return self.json_response({'error': 'Origin rejected'}, 403)
        try:
            length = int(self.headers.get('Content-Length', 0))
            if not 0 < length < 8192:
                raise ValueError('Invalid body size')
            body = json.loads(self.rfile.read(length))
            if not isinstance(body, dict):
                raise ValueError('Expected a JSON object')
            if self.path == '/broker-api/order':
                order = BROKER.execute(body.get('symbol'), body.get('side'), body.get('quantity'))
                return self.json_response({'order': order, 'account': BROKER.snapshot()})
            if self.path.startswith('/broker-api/'):
                BROKER.configure(self.path.rsplit('/', 1)[-1], body)
                return self.json_response(BROKER.snapshot())
            if self.path == '/lab-api/mode':
                mode = body.get('mode')
                if mode not in MODES:
                    raise ValueError('Unknown mode')
                with LOCK:
                    if ACTIVE:
                        return self.json_response({'error': 'Aguarde a campanha em execução.'}, 409)
                    ACTIVE = 'switching'
                    SWITCHING_TO = mode
                    CURRENT_MODE = 'unknown'
                    VERIFIED_STATE = None
                try:
                    select_host(mode)
                    remote(f'sudo {shlex.quote(CONFIG["lab_dir"] + "/strict-host.sh")} {runtime_mode(mode)} up', timeout=240)
                    state = inventory()
                    application = get('/api/latency/status')
                    VERIFIED_STATE = verified(mode, application, state)
                    CURRENT_MODE = mode
                    return self.json_response({'mode': mode, 'bpf_programs': len(state['programs']),
                                               'application': application, 'scenario': VERIFIED_STATE})
                finally:
                    with LOCK:
                        ACTIVE = None
                        SWITCHING_TO = None
            if self.path == '/lab-api/jobs':
                with LOCK:
                    if ACTIVE:
                        return self.json_response({'error': 'Uma campanha já está em execução.'}, 409)
                    if body.get('execution_strategy', 'sequential') != 'sequential':
                        raise ValueError('This lab uses sequential rounds across fixed control A and treatment B.')
                    modes = list(dict.fromkeys(body.get('modes', [])))
                    if not modes or any(mode not in MODES for mode in modes) or 'control' not in modes:
                        raise ValueError('Selecione controle e apenas cenários conhecidos.')
                    job = {'id': uuid.uuid4().hex[:12], 'created_at': time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()),
                           'status': 'queued', 'quality_gate_version': 7, 'protocol': PROTOCOL,
                           'inference_status': 'exploratory_only',
                           'measurement': 'Local k6 HTTP on each target; tmpfs samples; publish after round. Shared client CPU/memory overhead is not removed.' if DUAL else 'External k6 HTTP timing',
                           'execution_strategy': 'sequential', 'rounds': [], 'analysis': {}, 'modes': modes,
                           'method': 'Balanced round order; A/B differences include host effects and do not isolate instrumentation overhead' if DUAL else 'Williams crossover',
                           'infrastructure': CONFIG['public']}
                    for key, minimum, maximum, default in [('rate', 1, 500, 50), ('repetitions', 1, 30, 6),
                                                         ('warmup_seconds', 5, 300, 60), ('duration_seconds', 5, 600, 120)]:
                        value = int(body.get(key, default))
                        if not minimum <= value <= maximum:
                            raise ValueError(f'{key}: intervalo {minimum}–{maximum}')
                        job[key] = value
                    job['engine'] = EXPECTED_ENGINE
                    job['pilot'] = True  # No automatic scientific sufficiency threshold.
                    job['workload'] = body.get('workload', 'trade')
                    if job['workload'] not in ('trade', 'investment'):
                        raise ValueError('Unknown workload')
                    job['seed'] = int(body.get('seed', 20261111))
                    plan = balanced_plan(modes, job['repetitions'], job['seed'])
                    job['plan'] = plan
                    job['design'] = design_summary(plan)
                    job['runner_source_sha256'] = {name: hashlib.sha256((ROOT / name).read_bytes()).hexdigest()
                                                   for name in ('bench_server.py', 'bench_stats.py', 'load.js', 'experiment_design.py', 'scenario_state.py', 'datadog_export.py')}
                    job['limitations'] = ['Synthetic HTTP trade workload; does not establish microsecond matching or production exchange behavior.',
                                          'Spot virtualization and shared hardware can add jitter; inspect every round.',
                                          'USM service/network coverage differs from SDK internal spans.',
                                          'SDK and USM effects versus control include Agent cost; use Agent diagnostic for incremental effects.',
                                          'Zero BPF is checked before/after, not continuously; kernel BPF capability remains.',
                                          'Intervals are exploratory; no power analysis, equivalence or trading-safety conclusion.',
                                          'Measurements retain common correctness checks and execution counters; this is not an observer-free system.']
                    if DUAL:
                        job['limitations'] += ['A stays uninstrumented. A-versus-B includes host differences and does not isolate instrumentation overhead.',
                                                'Local k6, JSON encoding and tmpfs buffering consume CPU/memory during measurement; their absolute cost is not isolated.',
                                                'Controller/UI live on B; background activity is an additional asymmetry. Avoid browsing while measuring.',
                                                'Loopback HTTP latency is not physical-network or exchange wire latency.']
                    if not job['design']['positions_balanced']:
                        job['limitations'].append('Treatment positions are not balanced: complete the crossover cycle.')
                    if job['repetitions'] < 6 or job['warmup_seconds'] < 60 or job['duration_seconds'] < 60:
                        job['limitations'].append('Short pilot: insufficient to establish a stable overhead conclusion.')
                    ACTIVE = job['id']
                    JOBS[job['id']] = job
                    write_job(job)
                    threading.Thread(target=run_campaign, args=(job,), daemon=True).start()
                    return self.json_response({'id': job['id']}, 202)
            if self.path == '/lab-api/trade':
                with LOCK:
                    if ACTIVE:
                        return self.json_response({'error': 'Aguarde a campanha para não alterar a carga.'}, 409)
                    payload = json.dumps({'accountId': 900001, 'cpf': '00000000000', 'userName': 'Latency Lab Synthetic',
                                          'productCode': 'CDI_100', 'amount': 100, 'requestedBy': 'dogbank-lab-ui'}).encode()
                    request = urllib.request.Request(f'http://{CONFIG["sut_ip"]}:8091/api/investments/subscribe',
                                                     data=payload, headers={'Content-Type': 'application/json'})
                    start = time.perf_counter_ns()
                    with urllib.request.urlopen(request, timeout=10) as response:
                        result = json.load(response)
                    elapsed = (time.perf_counter_ns() - start) / 1e6
                    return self.json_response({'position': result, 'latency_ms': elapsed,
                                               'scope': 'Manual runner-to-application HTTP, includes connection setup.'})
            return self.json_response({'error': 'Unknown endpoint'}, 404)
        except (ValueError, KeyError, TypeError) as failure:
            return self.json_response({'error': str(failure)}, 400)
        except Exception as failure:
            return self.json_response({'error': str(failure)}, 502)


if __name__ == '__main__':
    try:
        if DUAL:
            CURRENT_MODE = 'control'
        select_host(CURRENT_MODE)
        VERIFIED_STATE = verified(CURRENT_MODE, get('/api/latency/status'), inventory())
    except Exception:
        CURRENT_MODE = 'unknown'
    http.server.ThreadingHTTPServer(('0.0.0.0', 8080), Handler).serve_forever()
