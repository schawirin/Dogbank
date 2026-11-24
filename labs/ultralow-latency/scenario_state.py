"""Validate observed instrumentation before presenting a scenario as ready."""
import time

MODES = ('control', 'ebpf', 'sdk', 'async-metrics', 'agent', 'internal-timers', 'sdk-runtime')


def validate_scenario(mode, application, inventory, expected_kernel, expected_engine=None):
    if mode not in MODES or application.get('mode') != mode:
        raise ValueError('Application does not match the requested scenario')
    sdk = mode in ('sdk', 'sdk-runtime')
    if application.get('java_agent_loaded') is not sdk:
        raise ValueError('Java agent does not match the requested scenario')
    if application.get('java_agent_count') != int(sdk):
        raise ValueError('Unexpected or missing Java agents')
    agent = mode not in ('control', 'internal-timers')
    if inventory.get('agent_running') is not agent or bool(inventory.get('agent_processes')) != agent:
        raise ValueError('Observed Agent container/processes do not match the requested scenario')
    if sdk and application.get('trace_rate_limit') != '100000':
        raise ValueError('SDK trace rate limit differs from the protocol')
    asynchronous = mode == 'async-metrics'
    if application.get('async_metrics', {}).get('enabled') is not asynchronous:
        raise ValueError('Async metrics do not match the requested scenario')
    programs = len(inventory['programs'])
    if bool(programs) != (mode == 'ebpf'):
        raise ValueError(f'BPF inventory does not match {mode}: {programs} programs')
    if inventory['kernel'] != expected_kernel:
        raise ValueError('Kernel changed; do not combine these measurements')
    observed_engine = application.get('engine') or {}
    if observed_engine.get('internal_timings_enabled') is not (mode == 'internal-timers'):
        raise ValueError('Internal timers differ from the requested scenario')
    if expected_engine and any(observed_engine.get(key) != value for key, value in expected_engine.items()):
        raise ValueError('Engine build does not match this experiment')
    return {'engine': application.get('engine'), 'mode': mode, 'java_agent_loaded': sdk, 'agent_running': agent,
            'internal_timings_enabled': mode == 'internal-timers', 'async_metrics_enabled': asynchronous,
            'bpf_programs': programs, 'kernel': inventory['kernel'], 'verified_at': int(time.time())}
