import io
import json
import tempfile
import threading
import unittest
from unittest.mock import patch

from paper_broker import PaperBroker


class PaperBrokerTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.threads = patch('paper_broker.threading.Thread').start()
        self.broker = PaperBroker(self.directory.name, 'localhost', threading.RLock(), lambda: False)
        self.broker.state['cash'] = '100.00'
        self.broker.state['initial_cash'] = '100.00'
        self.broker.quotes['DDOG']['price'] = 10

    def tearDown(self):
        patch.stopall()
        self.directory.cleanup()

    @staticmethod
    def acknowledge(request, **unused):
        order = json.loads(request.data)
        return io.BytesIO(json.dumps({**order, 'executionId': 'TEST-ACK', 'status': 'FILLED',
                                      'simulated': True, 'price': order['referencePrice'], 'engine': 'exchange-core',
                                      'engineVersion': '0.5.3', 'matchedOrderId': 123, 'executedAt': '2026-11-11T21:00:00Z'}).encode())

    def test_buy_sell_cash_cost_basis_and_profit(self):
        with patch('paper_broker.urllib.request.urlopen', side_effect=self.acknowledge):
            self.broker.execute('DDOG', 'BUY', 2)
            self.broker.quotes['DDOG']['price'] = 15
            self.broker.execute('DDOG', 'SELL', 1)
        result = self.broker.snapshot()
        self.assertEqual(result['cash'], 95)
        self.assertEqual(result['realized_pnl'], 5)
        self.assertEqual(result['unrealized_pnl'], 5)
        self.assertEqual(result['equity'], 110)
        self.assertEqual(result['positions'][0]['quantity'], 1)
        restored = PaperBroker(self.directory.name, 'localhost', threading.RLock(), lambda: False)
        self.assertEqual(restored.snapshot()['order_count'], 2)
        self.assertEqual(restored.snapshot()['cash'], 95)

    def test_reject_invalid_balance_and_position_before_backend(self):
        with patch('paper_broker.urllib.request.urlopen') as transport:
            with self.assertRaises(ValueError):
                self.broker.execute('DDOG', 'SELL', 1)
            with self.assertRaises(ValueError):
                self.broker.execute('DDOG', 'BUY', 11)
            with self.assertRaises(ValueError):
                self.broker.execute('DDOG', 'BUY', True)
            transport.assert_not_called()

    def test_benchmark_lock_prevents_trade_contamination(self):
        self.broker.busy = lambda: True
        with patch('paper_broker.urllib.request.urlopen') as transport:
            with self.assertRaises(ValueError):
                self.broker.execute('DDOG', 'BUY', 1)
            transport.assert_not_called()
        self.assertEqual(self.broker.snapshot()['cash'], 100)

    def test_unverified_scenario_does_not_execute_an_order(self):
        self.broker.current_mode = lambda: 'unknown'
        with patch('paper_broker.urllib.request.urlopen') as transport:
            with self.assertRaises(ValueError):
                self.broker.execute('DDOG', 'BUY', 1)
            transport.assert_not_called()
        self.assertEqual(self.broker.snapshot()['cash'], 100)

    def test_real_execution_acknowledgement_is_refused(self):
        with patch('paper_broker.urllib.request.urlopen', return_value=io.BytesIO(b'{"simulated":false,"status":"FILLED"}')):
            with self.assertRaises(ValueError):
                self.broker.execute('DDOG', 'BUY', 1)
        self.assertEqual(self.broker.snapshot()['order_count'], 0)


if __name__ == '__main__':
    unittest.main()
