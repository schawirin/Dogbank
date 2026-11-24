import unittest
from scenario_state import validate_scenario


class ScenarioStateTest(unittest.TestCase):
    def check(self, mode='control', sdk=False, asynchronous=False, programs=0, kernel='same', agent=None, timers=None):
        agent = mode not in ('control', 'internal-timers') if agent is None else agent
        timers = mode == 'internal-timers' if timers is None else timers
        return validate_scenario(mode, {'mode': mode, 'java_agent_loaded': sdk,
                                       'java_agent_count': int(sdk), 'trace_rate_limit': '100000',
                                       'engine': {'internal_timings_enabled': timers},
                                       'async_metrics': {'enabled': asynchronous}},
                                 {'programs': [{}] * programs, 'kernel': kernel, 'agent_running': agent,
                                  'agent_processes': ['agent'] if agent else []}, 'same')

    def test_control_rejects_residual_instrumentation(self):
        for options in ({'sdk': True}, {'programs': 1}, {'asynchronous': True}, {'agent': True}, {'timers': True}):
            with self.subTest(options=options), self.assertRaises(ValueError):
                self.check(**options)

    def test_treatment_requires_observed_instrumentation(self):
        for mode in ('sdk', 'ebpf', 'async-metrics'):
            with self.subTest(mode=mode), self.assertRaises(ValueError):
                self.check(mode=mode)
        self.assertTrue(self.check(mode='sdk', sdk=True)['java_agent_loaded'])
        self.assertEqual(self.check(mode='ebpf', programs=5)['bpf_programs'], 5)
        self.assertTrue(self.check(mode='async-metrics', asynchronous=True)['async_metrics_enabled'])

    def test_different_kernel_is_rejected(self):
        with self.assertRaises(ValueError):
            self.check(kernel='different')

    def test_legacy_or_different_engine_is_rejected(self):
        application = {'mode': 'control', 'java_agent_loaded': False,
                       'java_agent_count': 0,
                       'async_metrics': {'enabled': False}}
        inventory = {'programs': [], 'kernel': 'same', 'agent_running': False, 'agent_processes': []}
        expected = {'name': 'exchange-core', 'version': '0.5.3'}
        for engine in (None, {'name': 'mock', 'version': '0.5.3'},
                       {'name': 'exchange-core', 'version': '0.5.4-SNAPSHOT'}):
            application['engine'] = engine
            with self.subTest(engine=engine), self.assertRaises(ValueError):
                validate_scenario('control', application, inventory, 'same', expected)
        application['engine'] = {**expected, 'internal_timings_enabled': False}
        self.assertEqual(validate_scenario('control', application, inventory, 'same', expected)['engine'], application['engine'])

    def test_timer_diagnostic_has_no_agent(self):
        self.assertTrue(self.check(mode='internal-timers')['internal_timings_enabled'])
        with self.assertRaises(ValueError):
            self.check(mode='internal-timers', agent=True)


if __name__ == '__main__':
    unittest.main()
