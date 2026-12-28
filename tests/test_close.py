import unittest,json
from pathlib import Path
from close import run
class Checks(unittest.TestCase):
    def setUp(self):
        self.b=json.loads(Path('example/book.json').read_text())
        self.a=self.b['assets'][0]
    def test_breach_is_publishable_after_review(self):
        r=run(self.b)
        self.assertEqual((r['status'],r['risk_status']),('READY_FOR_REVIEW','BREACH'))
        self.assertEqual((r['pnl_gbp'],r['closing_gbp'],r['scenario_change_gbp']),('-11.91','28485.16','-5522.92'))
    def test_wrong_units(self):
        self.a['reported_units']='109'
        self.assertEqual(run(self.b)['status'],'BLOCKED')
    def test_wrong_cash(self):
        self.b['reported_cash']='8578'
        self.assertEqual(run(self.b)['risk_status'],'PROVISIONAL')
    def test_duplicate(self):
        self.b['events']*=2
        with self.assertRaises(ValueError):run(self.b)
    def test_price(self):
        self.a['prices'][1]='0'
        with self.assertRaises(ValueError):run(self.b)
    def test_short(self):
        self.b['events'][1]['units']='-101'
        with self.assertRaises(ValueError):run(self.b)
    def test_fx_only(self):
        self.b.update(assets=[],events=[],reported_cash='10000')
        r=run(self.b)
        self.assertEqual(r['pnl_gbp'],r['drivers_gbp']['currency'])
    def test_sell_income_flow(self):
        self.b.update(usd_per_eur=['1','1'],gbp_per_eur=['1','1'],reported_cash='13429')
        self.b['events'][1]['units']='-10'
        self.a.update(reported_units='90',prices=['242','242'])
        self.b['events'].append(dict(id='D',type='INCOME',asset=self.a['id'],amount='10'))
        r=run(self.b)
        self.assertEqual((r['pnl_gbp'],r['status']),('9.00','READY_FOR_REVIEW'))
