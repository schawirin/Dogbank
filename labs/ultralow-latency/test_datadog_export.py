import csv
import gzip
import tempfile
import unittest
from pathlib import Path
from datadog_export import DatadogExporter


class CaptureExporter(DatadogExporter):
    def __init__(self):
        self.calls = []

    def post(self, endpoint, series):
        self.calls.append((endpoint, series))
        return 202


class ExportTest(unittest.TestCase):
    def test_control_exports_exact_samples_without_sut_instrumentation(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            with gzip.open(root / 'r.csv.gz', 'wt', newline='') as handle:
                writer = csv.writer(handle)
                writer.writerow(['time', 'latency_ms', 'engine_command_latency_ms', 'venue_latency_ms'])
                writer.writerows([['2026-11-11T22:00:00Z', 2, .1, .3], ['2026-11-11T22:00:00Z', 4, .2, .5]])
            exporter = CaptureExporter()
            row = {'mode': 'control', 'block': 1, 'csv': 'r.csv.gz', 'valid': True, 'mean_ms': 3,
                   'p99_ms': 3.98, 'requests': 2, 'dropped_iterations': 0, 'before': {'programs': []},
                   'telemetry': {'java_agent_loaded': False}, 'host_steal_percent': 0}
            receipt = exporter.publish_round({'id': 'test', 'workload': 'trade'}, row, root)
            self.assertEqual(receipt['samples'], {'http': 2, 'engine_command': 2, 'venue': 2})
            self.assertEqual(exporter.calls[0][1][0]['points'][0][1], [2, 4])
            self.assertIn('scenario:control', exporter.calls[0][1][0]['tags'])
            self.assertIn('source:external-runner', exporter.calls[0][1][0]['tags'])
            requests = next(s for s in exporter.calls[1][1] if s['metric'].endswith('.requests'))
            self.assertEqual(requests['type'], 3)
            self.assertEqual(requests['points'][0]['value'], 2)

    def test_summary_publishes_pooled_percentile_as_a_single_snapshot(self):
        exporter = CaptureExporter()
        summary = {'requests': 1000, 'rounds': 3, 'paired_rounds': 3, 'mean_ms': 2,
                   'p50_ms': 1.8, 'p95_ms': 4, 'p99_ms': 7,
                   'mean_evidence': 'insufficient_rounds', 'delta_95ci_ms': [-.1, .5]}
        exporter.publish_summary({'id': 'study', 'workload': 'trade', 'analysis': {'sdk': summary}, 'rounds': []})
        metrics = {s['metric']: s for s in exporter.calls[0][1]}
        self.assertEqual(metrics['dogbank.bench.summary.http.p99_ms']['points'][0]['value'], 7)
        self.assertEqual(len(metrics['dogbank.bench.summary.http.p99_ms']['points']), 1)
        self.assertEqual(metrics['dogbank.bench.summary.evidence_sufficient']['points'][0]['value'], 0)
        self.assertEqual(metrics['dogbank.bench.summary.ci95_low_ms']['points'][0]['value'], -.1)


if __name__ == '__main__':
    unittest.main()
