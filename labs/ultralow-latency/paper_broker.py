"""Paper portfolio and market references. Never connects to a real broker."""
import concurrent.futures
import csv
import io
import json
import math
import random
import re
import threading
import time
import urllib.request
from decimal import Decimal, ROUND_HALF_UP
from pathlib import Path

DEFAULTS = {
    'DDOG': ('Datadog', 180), 'NVDA': ('NVIDIA', 200), 'MSFT': ('Microsoft', 500),
    'AAPL': ('Apple', 250), 'AMZN': ('Amazon', 260), 'GOOGL': ('Alphabet', 300),
    'META': ('Meta', 700), 'TSLA': ('Tesla', 400), 'AMD': ('AMD', 230),
}


def money(value):
    return Decimal(str(value)).quantize(Decimal('.01'), rounding=ROUND_HALF_UP)


class PaperBroker:
    def __init__(self, directory, sut_ip, action_lock, busy, s3=None, bucket=None, current_mode=lambda: 'control'):
        self.path = Path(directory) / 'paper-broker.json'
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self.sut_ip, self.action_lock, self.busy = sut_ip, action_lock, busy
        self.s3, self.bucket = s3, bucket
        self.current_mode = current_mode
        self.lock = threading.RLock()
        self.rng = random.Random(20261111)
        self.state = {'version': 1, 'cash': '100000.00', 'initial_cash': '100000.00',
                      'positions': {}, 'orders': [], 'watchlist': list(DEFAULTS), 'source_mode': 'auto',
                      'robot': {'enabled': False, 'interval_seconds': 5, 'max_orders': 50,
                                'quantity': 1, 'symbols': ['DDOG', 'NVDA', 'MSFT'], 'executed': 0}}
        if not self.path.exists() and self.s3:
            try:
                self.s3.download_file(self.bucket, 'campaigns/broker/state.json', str(self.path))
            except Exception:
                pass
        if self.path.exists():
            self.state.update(json.loads(self.path.read_text()))
        self.state['robot']['enabled'] = False
        self.quotes = {}
        self.last_fetch = 0
        self.feed_error = None
        self.robot_error = None
        for symbol in self.state['watchlist']:
            self.quotes[symbol] = self.state.get('quote_cache', {}).get(symbol) or self.synthetic(symbol)
            if self.quotes[symbol]['source'] != 'synthetic':
                self.quotes[symbol]['stale'] = True
        threading.Thread(target=self.market_loop, name='market-references', daemon=True).start()
        threading.Thread(target=self.robot_loop, name='paper-robot', daemon=True).start()

    def synthetic(self, symbol):
        name, base = DEFAULTS.get(symbol, (symbol, 100))
        now = int(time.time())
        values = []
        price = float(base)
        for index in range(90):
            price = round(price * math.exp(self.rng.gauss(0, .0008)), 2)
            values.append({'time': now - (89 - index) * 60, 'price': price})
        return {'symbol': symbol, 'name': name, 'price': price, 'previous_close': base,
                'change_percent': (price / base - 1) * 100, 'currency': 'USD',
                'source': 'synthetic', 'asof': now, 'market_open': False, 'history': values, 'stale': False}

    @staticmethod
    def yahoo(symbol):
        url = f'https://query1.finance.yahoo.com/v8/finance/chart/{symbol}?interval=1m&range=1d'
        request = urllib.request.Request(url, headers={'User-Agent': 'Mozilla/5.0'})
        with urllib.request.urlopen(request, timeout=8) as response:
            chart = json.load(response)['chart']['result'][0]
        meta = chart['meta']
        price = float(meta['regularMarketPrice'])
        previous = float(meta.get('chartPreviousClose') or meta.get('previousClose') or price)
        regular = meta.get('currentTradingPeriod', {}).get('regular', {})
        history = [{'time': stamp, 'price': float(value)} for stamp, value in
                   zip(chart.get('timestamp', []), chart['indicators']['quote'][0]['close']) if value is not None]
        return {'symbol': symbol, 'name': meta.get('shortName', DEFAULTS.get(symbol, (symbol,))[0]),
                'price': price, 'previous_close': previous, 'change_percent': 100 * (price / previous - 1),
                'currency': meta.get('currency', 'USD'), 'source': 'Yahoo Finance',
                'asof': meta['regularMarketTime'], 'market_open': regular.get('start', 0) <= time.time() < regular.get('end', 0),
                'history': history[-120:], 'stale': False, 'url': f'https://finance.yahoo.com/quote/{symbol}/'}

    def save(self):
        self.state['quote_cache'] = {symbol: self.quotes[symbol] for symbol in self.state['watchlist']}
        temporary = self.path.with_suffix('.tmp')
        temporary.write_text(json.dumps(self.state, indent=2))
        temporary.replace(self.path)
        if self.s3:
            self.s3.upload_file(str(self.path), self.bucket, 'campaigns/broker/state.json')

    def market_loop(self):
        while True:
            try:
                if self.busy():
                    time.sleep(2)
                    continue
                with self.lock:
                    symbols = self.state['watchlist'].copy()
                    mode = self.state['source_mode']
                if mode == 'auto' and time.time() - self.last_fetch >= 60:
                    self.last_fetch = time.time()
                    def fetch(symbol):
                        try:
                            return symbol, self.yahoo(symbol), None
                        except Exception as failure:
                            return symbol, None, str(failure)
                    with concurrent.futures.ThreadPoolExecutor(max_workers=3) as pool:
                        fetched = list(pool.map(fetch, symbols))
                    with self.lock:
                        failures = []
                        for symbol, quote, error in fetched:
                            if symbol not in self.state['watchlist']:
                                continue
                            if quote:
                                self.quotes[symbol] = quote
                            else:
                                failures.append(error)
                                self.quotes[symbol]['stale'] = self.quotes[symbol]['source'] != 'synthetic'
                        self.feed_error = 'Yahoo indisponível para alguns símbolos; usando cache ou preços sintéticos identificados.' if failures else None
                with self.lock:
                    for symbol in symbols:
                        quote = self.quotes.get(symbol)
                        if quote and (mode == 'synthetic' or quote['source'] == 'synthetic'):
                            price = round(quote['price'] * math.exp(self.rng.gauss(0, .0005)), 2)
                            quote.update(price=price, asof=int(time.time()), source='synthetic', stale=False,
                                         change_percent=100 * (price / quote['previous_close'] - 1))
                            quote['history'] = (quote['history'] + [{'time': int(time.time()), 'price': price}])[-120:]
                time.sleep(2)
            except Exception as failure:
                self.feed_error = str(failure)
                time.sleep(5)

    def execute(self, symbol, side, quantity, origin='manual'):
        symbol = str(symbol).upper().strip()
        if side not in ('BUY', 'SELL') or type(quantity) is not int or not 1 <= quantity <= 10000:
            raise ValueError('Ordem inválida: informe compra/venda e quantidade de 1 a 10000.')
        with self.action_lock:
            if self.current_mode() == 'unknown':
                raise ValueError('Cenário não validado. Ative um cenário antes de operar.')
            if self.busy():
                raise ValueError('Robô e ordens manuais ficam pausados durante o benchmark.')
            with self.lock:
                quote = self.quotes.get(symbol)
                if not quote or symbol not in self.state['watchlist']:
                    raise ValueError('Selecione um ticker salvo na lista.')
                if quote['currency'] != 'USD':
                    raise ValueError('A carteira de demonstração usa ativos cotados em USD.')
                price = money(quote['price'])
                gross = money(price * quantity)
                cash = money(self.state['cash'])
                position = self.state['positions'].get(symbol, {'quantity': 0, 'average_price': str(price)})
                if side == 'BUY' and gross > cash:
                    raise ValueError('Saldo virtual insuficiente.')
                if side == 'SELL' and position['quantity'] < quantity:
                    raise ValueError('A quantidade de venda supera a posição virtual.')
                source, asof = quote['source'], quote['asof']
            payload = json.dumps({'symbol': symbol, 'side': side, 'quantity': quantity, 'referencePrice': float(price)}).encode()
            request = urllib.request.Request(f'http://{self.sut_ip}:8091/api/trades/mock', data=payload,
                                             headers={'Content-Type': 'application/json'})
            start = time.perf_counter_ns()
            with urllib.request.urlopen(request, timeout=10) as response:
                acknowledgement = json.load(response)
            elapsed = (time.perf_counter_ns() - start) / 1e6
            if not acknowledgement.get('simulated') or acknowledgement.get('status') != 'FILLED':
                raise ValueError('Backend não confirmou uma execução simulada.')
            if acknowledgement.get('engine') != 'exchange-core' or acknowledgement.get('engineVersion') != '0.5.3' or not acknowledgement.get('matchedOrderId'):
                raise ValueError('Backend não confirmou matching no Exchange Core esperado.')
            if money(acknowledgement.get('price', 0)) != price:
                raise ValueError('Preço executado não corresponde à referência simulada.')
            if acknowledgement.get('symbol') != symbol or acknowledgement.get('side') != side or acknowledgement.get('quantity') != quantity:
                raise ValueError('A confirmação não corresponde à ordem enviada.')
            with self.lock:
                average = Decimal(position['average_price'])
                realized = Decimal(0)
                if side == 'BUY':
                    total = position['quantity'] + quantity
                    average = (average * position['quantity'] + gross) / total
                    self.state['positions'][symbol] = {'quantity': total, 'average_price': str(average)}
                    cash -= gross
                else:
                    realized = money((price - average) * quantity)
                    remaining = position['quantity'] - quantity
                    if remaining:
                        self.state['positions'][symbol]['quantity'] = remaining
                    else:
                        self.state['positions'].pop(symbol, None)
                    cash += gross
                self.state['cash'] = str(cash)
                order = {'id': acknowledgement['executionId'], 'symbol': symbol, 'side': side,
                         'quantity': quantity, 'price': float(price), 'gross': float(gross),
                         'realized_pnl': float(realized), 'latency_ms': elapsed, 'origin': origin,
                         'status': 'FILLED', 'executed_at': acknowledgement['executedAt'],
                         'engine': acknowledgement['engine'], 'engine_version': acknowledgement['engineVersion'],
                         'matched_order_id': acknowledgement['matchedOrderId'],
                         'engine_command_latency_ms': acknowledgement.get('engineCommandLatencyMs'),
                         'venue_latency_ms': acknowledgement.get('venueLatencyMs'),
                         'quote_source': source, 'quote_asof': asof, 'mode': self.current_mode()}
                self.state['orders'].append(order)
                self.save()
                return order

    def configure(self, kind, body):
        with self.action_lock:
            if self.busy():
                raise ValueError('Aguarde o benchmark para alterar a simulação.')
            with self.lock:
                if kind == 'watchlist':
                    symbol = str(body.get('symbol', '')).upper().strip()
                    if not re.fullmatch(r'[A-Z][A-Z0-9.\-]{0,14}', symbol):
                        raise ValueError('Ticker inválido.')
                    if body.get('action') == 'remove':
                        if symbol in self.state['positions']:
                            raise ValueError('Encerre a posição antes de remover o ticker.')
                        self.state['watchlist'] = [item for item in self.state['watchlist'] if item != symbol]
                    elif symbol not in self.state['watchlist']:
                        if len(self.state['watchlist']) >= 15:
                            raise ValueError('Limite de 15 tickers na demonstração.')
                        self.state['watchlist'].append(symbol)
                        self.quotes[symbol] = self.synthetic(symbol)
                    self.last_fetch = 0
                elif kind == 'source':
                    mode = body.get('mode')
                    if mode not in ('auto', 'synthetic'):
                        raise ValueError('Fonte inválida.')
                    self.state['source_mode'] = mode
                    if mode == 'synthetic':
                        self.quotes = {symbol: self.synthetic(symbol) for symbol in self.state['watchlist']}
                    self.last_fetch = 0
                elif kind == 'robot':
                    robot = self.state['robot']
                    if not body.get('enabled'):
                        robot['enabled'] = False
                    else:
                        symbols = list(dict.fromkeys(body.get('symbols', [])))
                        if not symbols or any(symbol not in self.state['watchlist'] for symbol in symbols):
                            raise ValueError('Selecione tickers salvos para o robô.')
                        interval, maximum, quantity = (int(body.get(key, default)) for key, default in
                                                        [('interval_seconds', 5), ('max_orders', 50), ('quantity', 1)])
                        if not 2 <= interval <= 60 or not 1 <= maximum <= 500 or not 1 <= quantity <= 100:
                            raise ValueError('Use intervalo de 2–60 s, 1–500 ordens e 1–100 ações por ordem.')
                        robot.update(enabled=True, interval_seconds=interval, max_orders=maximum,
                                     quantity=quantity, symbols=symbols, executed=0)
                        self.robot_error = None
                else:
                    raise ValueError('Ação desconhecida.')
                self.save()

    def robot_loop(self):
        next_trade = 0
        while True:
            time.sleep(.5)
            with self.lock:
                robot = self.state['robot'].copy()
            if not robot['enabled'] or self.busy() or time.monotonic() < next_trade:
                continue
            if robot['executed'] >= robot['max_orders']:
                with self.lock:
                    self.state['robot']['enabled'] = False
                    self.save()
                continue
            symbol = robot['symbols'][robot['executed'] % len(robot['symbols'])]
            with self.lock:
                owned = self.state['positions'].get(symbol, {}).get('quantity', 0)
            side = 'SELL' if owned >= robot['quantity'] else 'BUY'
            try:
                self.execute(symbol, side, robot['quantity'], origin='robot')
                self.robot_error = None
            except Exception as failure:
                if self.busy():
                    continue
                self.robot_error = str(failure)
                with self.lock:
                    self.state['robot']['enabled'] = False
                    self.save()
                continue
            with self.lock:
                self.state['robot']['executed'] += 1
                self.save()
            next_trade = time.monotonic() + robot['interval_seconds']

    def snapshot(self):
        with self.lock:
            positions = []
            for symbol, position in self.state['positions'].items():
                price = self.quotes.get(symbol, {}).get('price', float(position['average_price']))
                positions.append({'symbol': symbol, **position, 'price': price,
                                  'market_value': price * position['quantity'],
                                  'unrealized_pnl': (price - float(position['average_price'])) * position['quantity']})
            cash = float(self.state['cash'])
            orders = self.state['orders']
            equity = cash + sum(item['market_value'] for item in positions)
            current_orders = [item for item in orders if item.get('engine') == 'exchange-core']
            robot = self.state['robot'].copy()
            robot['paused_by_benchmark'] = bool(self.busy()) and robot['enabled']
            return {'cash': cash, 'equity': equity, 'initial_cash': float(self.state['initial_cash']),
                    'unrealized_pnl': sum(item['unrealized_pnl'] for item in positions),
                    'realized_pnl': sum(item['realized_pnl'] for item in orders),
                    'total_return': equity - float(self.state['initial_cash']), 'order_count': len(orders),
                    'mean_latency_ms': sum(item['latency_ms'] for item in current_orders) / len(current_orders) if current_orders else None,
                    'positions': positions, 'orders': list(reversed(orders[-100:])),
                    'quotes': [dict(self.quotes[symbol]) for symbol in self.state['watchlist']],
                    'watchlist': self.state['watchlist'].copy(), 'source_mode': self.state['source_mode'],
                    'robot': robot, 'robot_error': self.robot_error, 'feed_error': self.feed_error,
                    'last_fetch': self.last_fetch, 'benchmark_active': bool(self.busy()), 'simulated': True}

    def orders_csv(self):
        with self.lock:
            buffer = io.StringIO()
            fields = ['id', 'executed_at', 'symbol', 'side', 'quantity', 'price', 'gross',
                      'realized_pnl', 'latency_ms', 'origin', 'mode', 'quote_source', 'quote_asof',
                      'engine', 'engine_version', 'matched_order_id', 'engine_command_latency_ms', 'venue_latency_ms']
            writer = csv.DictWriter(buffer, fieldnames=fields, extrasaction='ignore')
            writer.writeheader()
            writer.writerows(self.state['orders'])
            return buffer.getvalue().encode('utf-8-sig')
