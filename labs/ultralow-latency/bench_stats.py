"""Round-paired uncertainty estimates; individual requests are not independent trials."""
import csv
import gzip
import random
import statistics


def percentile(values, q):
    ordered = sorted(values)
    if not ordered:
        return None
    index = (len(ordered) - 1) * q
    low = int(index)
    high = min(low + 1, len(ordered) - 1)
    return ordered[low] + (ordered[high] - ordered[low]) * (index - low)


def paired_interval(pairs, seed=20261111):
    if len(pairs) < 6:
        return None
    rng = random.Random(seed)
    differences = [treatment - control for treatment, control in pairs]
    draws = [statistics.mean(rng.choices(differences, k=len(differences))) for _ in range(5000)]
    return [percentile(draws, .025), percentile(draws, .975)]


def analyze(rounds, directory):
    valid = [row for row in rounds if row.get('valid')]
    reference = {row['block']: row for row in valid if row['mode'] == 'control'}
    result = {}
    for mode in dict.fromkeys(row['mode'] for row in rounds):
        rows = [row for row in valid if row['mode'] == mode]
        samples = []
        additional = {'engine_command': [], 'venue': []}
        for row in rows:
            with gzip.open(directory / row['csv'], 'rt') as handle:
                for item in csv.DictReader(handle):
                    samples.append(float(item['latency_ms']))
                    for scope, column in (('engine_command', 'engine_command_latency_ms'), ('venue', 'venue_latency_ms')):
                        if item.get(column): additional[scope].append(float(item[column]))
        if not samples:
            continue
        pairs = [(row['mean_ms'], reference[row['block']]['mean_ms']) for row in rows
                 if row['block'] in reference]
        delta = statistics.mean(t - c for t, c in pairs) if pairs else None
        baseline = statistics.mean(c for _, c in pairs) if pairs else None
        interval = paired_interval(pairs) if mode != 'control' else None
        result[mode] = {
            'requests': len(samples), 'rounds': len(rows), 'mean_ms': statistics.mean(samples),
            'p50_ms': percentile(samples, .5), 'p95_ms': percentile(samples, .95),
            'p99_ms': percentile(samples, .99), 'p999_ms': percentile(samples, .999),
            'paired_rounds': len(pairs), 'delta_mean_ms': delta,
            'delta_percent': 100 * delta / baseline if baseline else None,
            'delta_95ci_ms': interval,
            'mean_evidence': ('insufficient_rounds' if interval is None else
                              'exploratory_includes_zero' if interval[0] <= 0 <= interval[1] else 'exploratory_difference'),
            'inference_status': 'exploratory_only',
            'evidence_sufficient': False,
            'tail_evidence': 'limited_samples' if len(samples) < 100000 else 'inspect_round_variation',
        }
        for scope, values in additional.items():
            if values:
                result[mode][scope] = {'mean_ms': statistics.mean(values), 'p50_ms': percentile(values, .5),
                                       'p95_ms': percentile(values, .95), 'p99_ms': percentile(values, .99)}
        clean_b = {row['block']: row for row in valid if row['mode'] == 'control-b'}
        if clean_b and mode not in ('control', 'control-b'):
            paired_b = [(row['mean_ms'], clean_b[row['block']]['mean_ms']) for row in rows if row['block'] in clean_b]
            if paired_b:
                result[mode]['versus_control_b'] = {
                    'paired_rounds': len(paired_b),
                    'delta_mean_ms': statistics.mean(t - c for t, c in paired_b),
                    'delta_95ci_ms': paired_interval(paired_b),
                    'interpretation': 'Within-B configuration difference; local observer and temporal drift remain.'}
        if clean_b:
            result[mode]['comparison_scope'] = 'A versus B includes host differences; not isolated instrumentation overhead'
        agent = {row['block']: row for row in valid if row['mode'] == 'agent'}
        if mode not in ('agent', 'control', 'internal-timers'):
            paired_agent = [(row['mean_ms'], agent[row['block']]['mean_ms']) for row in rows if row['block'] in agent]
            if paired_agent:
                result[mode]['versus_agent'] = {
                    'paired_rounds': len(paired_agent),
                    'delta_mean_ms': statistics.mean(t - c for t, c in paired_agent),
                    'delta_95ci_ms': paired_interval(paired_agent),
                    'interpretation': 'Incremental configuration effect with Agent present; exploratory, interactions remain.'}
    return result
