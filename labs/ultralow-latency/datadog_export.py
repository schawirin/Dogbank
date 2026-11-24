"""Publish completed measurements from the runner; never add an Agent to the control SUT."""
import collections
import csv
import datetime
import gzip
import json
import math
import time
import urllib.error
import urllib.request
from pathlib import Path


class DatadogExporter:
    def __init__(self, environment):
        fields = dict(line.split('=', 1) for line in Path(environment).read_text().splitlines()
                      if '=' in line and not line.startswith('#'))
        self.key = fields['DD_API_KEY'].strip().strip('\"\'')
        self.site = fields.get('DD_SITE', 'datadoghq.com').strip().strip('\"\'')
        if self.site != 'datadoghq.com':
            raise ValueError('Configure an explicitly supported Datadog intake site')

    def post(self, endpoint, series):
        body = json.dumps({'series': series}, allow_nan=False).encode()
        request = urllib.request.Request(f'https://api.{self.site}{endpoint}', data=body,
                                         headers={'DD-API-KEY': self.key, 'Content-Type': 'application/json'})
        for attempt in range(3):
            try:
                with urllib.request.urlopen(request, timeout=20) as response:
                    return response.status
            except urllib.error.HTTPError as failure:
                if failure.code not in (429, 500, 502, 503, 504) or attempt == 2:
                    raise RuntimeError(f'Datadog intake HTTP {failure.code}') from None
            except OSError:
                if attempt == 2:
                    raise RuntimeError('Datadog intake network failure') from None
            time.sleep(1 + attempt)

    @staticmethod
    def tags(job, mode, block=None):
        engine = 'exchange-core-0.5.3' if job['workload'] == 'trade' else 'investment-flow'
        tags = ['env:latency-lab', 'service:dogbank-benchmark', 'project:dogbank-latency',
                'source:' + ('local-k6-post-round' if job.get('protocol') == 'dual-host-local-http-v3' else 'external-runner'), f'study_id:{job["id"]}', f'scenario:{mode}',
                f'workload:{job["workload"]}', f'engine:{engine}',
                'pilot:' + str(bool(job.get('pilot'))).lower()]
        if job.get('protocol') == 'dual-host-local-http-v3':
            tags.append('host_role:' + ('control' if mode == 'control' else 'treatment'))
        tags.append('protocol:' + job.get('protocol', 'legacy'))
        if block is not None:
            tags.append(f'block:{block}')
        return tags

    @staticmethod
    def gauge(name, value, stamp, tags):
        return {'metric': 'dogbank.bench.' + name, 'type': 3,
                'points': [{'timestamp': stamp, 'value': float(value)}], 'tags': tags}

    def publish_round(self, job, row, folder):
        tags = self.tags(job, row['mode'], row['block'])
        samples = {'http': collections.defaultdict(list), 'engine_command': collections.defaultdict(list),
                   'venue': collections.defaultdict(list)}
        columns = {'http': 'latency_ms', 'engine_command': 'engine_command_latency_ms', 'venue': 'venue_latency_ms'}
        with gzip.open(folder / row['csv'], 'rt') as handle:
            for record in csv.DictReader(handle):
                stamp = int(datetime.datetime.strptime(record['time'][:19], '%Y-%m-%dT%H:%M:%S').replace(
                    tzinfo=datetime.timezone.utc).timestamp())
                for scope, column in columns.items():
                    if record.get(column):
                        value = float(record[column])
                        if not math.isfinite(value) or value < 0:
                            raise ValueError('Invalid latency sample; export refused')
                        samples[scope][stamp].append(value)
        series = [{'metric': f'dogbank.bench.{scope}_latency_ms', 'type': 'distribution',
                   'points': [[stamp, values] for stamp, values in sorted(points.items())],
                   'tags': tags + ['valid:' + str(row['valid']).lower()]}
                  for scope, points in samples.items() if points]
        receipt = {'distribution_status': self.post('/api/v1/distribution_points', series),
                   'samples': {scope: sum(map(len, points.values())) for scope, points in samples.items()}}
        stamp = int(time.time())
        values = {'http.mean_ms': row['mean_ms'], 'http.p95_ms': row.get('p95_ms'), 'http.p99_ms': row['p99_ms'],
                  'engine_command.mean_ms': row.get('engine_mean_ms'), 'venue.mean_ms': row.get('venue_mean_ms'),
                  'requests': row['requests'], 'error_count': row.get('measured_errors', 0),
                  'dropped_iterations': row['dropped_iterations'], 'valid': int(row['valid']),
                  'bpf_programs': len(row['before']['programs']),
                  'sdk_loaded': int(row['telemetry']['java_agent_loaded']),
                  'agent_running': int(row['before'].get('agent_running', False)),
                  'internal_timers': int(row['telemetry'].get('engine', {}).get('internal_timings_enabled', False)),
                  'cpu_steal_percent': row['host_steal_percent']}
        series = [self.gauge('round.' + key, value, stamp, tags) for key, value in values.items() if value is not None]
        receipt['gauge_status'] = self.post('/api/v2/series', series)
        receipt.update(exported_at=stamp, source='local-k6-post-round' if job.get('protocol') == 'dual-host-local-http-v3' else 'external-runner')
        return receipt

    def publish_summary(self, job):
        stamp = int(time.time())
        series = []
        for mode, result in job['analysis'].items():
            tags = self.tags(job, mode)
            rows = [row for row in job['rounds'] if row['mode'] == mode]
            values = {'requests': result['requests'], 'valid_rounds': result['rounds'],
                      'invalid_rounds': sum(not row['valid'] for row in rows),
                      'error_count': sum(row.get('measured_errors', 0) for row in rows),
                      'dropped_iterations': sum(row['dropped_iterations'] for row in rows),
                      'paired_rounds': result['paired_rounds'], 'delta_mean_ms': result.get('delta_mean_ms'),
                      'delta_percent': result.get('delta_percent'),
                      'evidence_sufficient': 0,
                      'http.mean_ms': result['mean_ms'], 'http.p50_ms': result['p50_ms'],
                      'http.p95_ms': result['p95_ms'], 'http.p99_ms': result['p99_ms']}
            if result.get('delta_95ci_ms'):
                values.update(ci95_low_ms=result['delta_95ci_ms'][0], ci95_high_ms=result['delta_95ci_ms'][1])
            if result.get('versus_control_b'):
                values['versus_control_b.delta_mean_ms'] = result['versus_control_b']['delta_mean_ms']
            if result.get('versus_agent'):
                values['versus_agent.delta_mean_ms'] = result['versus_agent']['delta_mean_ms']
            for scope in ('engine_command', 'venue'):
                for key, value in result.get(scope, {}).items():
                    if key.endswith('_ms'):
                        values[scope + '.' + key] = value
            series.extend(self.gauge('summary.' + key, value, stamp, tags) for key, value in values.items() if value is not None)
        return {'gauge_status': self.post('/api/v2/series', series), 'series': len(series),
                'exported_at': stamp, 'source': 'local-k6-post-round' if job.get('protocol') == 'dual-host-local-http-v3' else 'external-runner', 'summary_snapshot': True}
