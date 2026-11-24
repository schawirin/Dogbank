import copy
import unittest

from report_view import campaign_view


class ReportViewTest(unittest.TestCase):
    def test_historical_calibration_is_hidden_without_changing_audit_data(self):
        source = {'id': 'example', 'protocol': 'dual-host-local-http-v3',
                  'modes': ['control', 'control-b', 'ebpf', 'sdk'],
                  'plan': [{'mode': mode} for mode in ('control', 'control-b', 'ebpf', 'sdk')],
                  'rounds': [{'mode': mode} for mode in ('control', 'control-b', 'ebpf', 'sdk')],
                  'analysis': {'control': {'mean_ms': 5}, 'control-b': {'mean_ms': 4},
                               'ebpf': {'mean_ms': 4.5, 'versus_control_b': {'delta_mean_ms': .5}},
                               'sdk': {'mean_ms': 6}}, 'limitations': ['A/B includes host differences.']}
        unchanged = copy.deepcopy(source)
        result = campaign_view(source)
        self.assertEqual(source, unchanged)
        self.assertEqual(result['planned_rounds'], 3)
        self.assertEqual(len(result['rounds']), 3)
        self.assertNotIn('control-b', result['analysis'])
        self.assertNotIn('versus_control_b', result['analysis']['ebpf'])
        self.assertEqual([row['scenario'] for row in result['ranking']], ['ebpf', 'control', 'sdk'])

    def test_running_campaign_has_no_invented_ranking(self):
        result = campaign_view({'id': 'queued', 'modes': ['control', 'sdk', 'ebpf'],
                                'plan': [{'mode': mode} for mode in ('control', 'sdk', 'ebpf')],
                                'rounds': [], 'analysis': {}})
        self.assertEqual(result['ranking'], [])
        self.assertEqual(result['planned_rounds'], 3)
