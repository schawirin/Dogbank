import csv
import gzip
import statistics
import tempfile
import unittest
from pathlib import Path

from bench_stats import analyze, paired_interval, percentile


class CampaignStatisticsTest(unittest.TestCase):
    def test_uncertainty_uses_independent_rounds(self):
        self.assertIsNone(paired_interval([(11, 10)] * 2))
        self.assertIsNone(paired_interval([(11, 10)] * 5))
        self.assertEqual(paired_interval([(11, 10)] * 6), [1, 1])
        low, high = paired_interval([(9, 10), (11, 10), (9, 10), (11, 10), (10, 10), (10, 10)])
        self.assertLess(low, 0)
        self.assertGreater(high, 0)

    def test_pool_requests_and_exclude_invalid_rounds(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            rounds = []
            for block in range(1, 7):
                for mode, values in [('control', [10, 20]), ('sdk', [11, 21])]:
                    filename = f'{block}-{mode}.csv.gz'
                    with gzip.open(root / filename, 'wt', newline='') as handle:
                        writer = csv.writer(handle)
                        writer.writerow(['latency_ms'])
                        writer.writerows([[value] for value in values])
                    rounds.append({'block': block, 'mode': mode, 'valid': True,
                                   'mean_ms': statistics.mean(values), 'csv': filename})
            rounds.append({'block': 7, 'mode': 'sdk', 'valid': False, 'mean_ms': 999, 'csv': 'absent'})
            result = analyze(rounds, root)['sdk']
            self.assertEqual(result['requests'], 12)
            self.assertEqual(result['mean_ms'], 16)
            self.assertEqual(result['p99_ms'], 21)
            self.assertEqual(result['delta_mean_ms'], 1)
            self.assertEqual(result['delta_95ci_ms'], [1, 1])
            self.assertFalse(result['evidence_sufficient'])
            self.assertEqual(result['inference_status'], 'exploratory_only')

    def test_dual_hosts_do_not_confuse_host_offset_with_instrumentation(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            rounds = []
            for mode, value in [('control', 10), ('control-b', 20), ('sdk', 21)]:
                filename = mode + '.csv.gz'
                with gzip.open(root / filename, 'wt') as handle:
                    handle.write(f'latency_ms\n{value}\n')
                rounds.append({'block': 1, 'mode': mode, 'valid': True,
                               'mean_ms': value, 'csv': filename})
            result = analyze(rounds, root)['sdk']
            self.assertEqual(result['delta_mean_ms'], 11)
            self.assertEqual(result['versus_control_b']['delta_mean_ms'], 1)
            self.assertIsNone(result['versus_control_b']['delta_95ci_ms'])
            self.assertFalse(result['evidence_sufficient'])

    def test_interpolated_percentile(self):
        self.assertEqual(percentile([0, 10, 20, 30], .5), 15)


if __name__ == '__main__':
    unittest.main()
