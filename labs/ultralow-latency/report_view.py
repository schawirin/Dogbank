"""Presentation of campaigns; original reports remain available for audit."""
import copy


def campaign_view(original):
    report = copy.deepcopy(original)
    report['modes'] = [mode for mode in report.get('modes', []) if mode != 'control-b']
    report['rounds'] = [row for row in report.get('rounds', []) if row['mode'] != 'control-b']
    report['plan'] = [row for row in report.get('plan', []) if row['mode'] != 'control-b']
    report['planned_rounds'] = len(report['plan'])
    if 'control-b' in original.get('modes', []):
        report['design'] = {'scope': 'primary_scenarios_only',
                            'note': 'View of primary scenarios. Original execution design is preserved in the audit report.'}
    report['analysis'] = {mode: {key: value for key, value in result.items() if key != 'versus_control_b'}
                          for mode, result in report.get('analysis', {}).items() if mode != 'control-b'}
    if report.get('protocol') == 'dual-host-local-http-v3':
        report['method'] = 'Sequential local HTTP rounds. A is control; B runs SDK or USM. Differences include host effects.'
    report['limitations'] = [item for item in report.get('limitations', []) if 'control-b' not in item]
    report['ranking'] = [{'rank': index + 1, 'scenario': mode, 'mean_ms': result['mean_ms']}
                         for index, (mode, result) in enumerate(sorted(
                             ((mode, result) for mode, result in report['analysis'].items()
                              if mode in ('control', 'ebpf', 'sdk') and result.get('mean_ms') is not None),
                             key=lambda item: item[1]['mean_ms']))]
    report['ranking_scope'] = 'Observed HTTP latency, not isolated instrumentation overhead.'
    report['audit_report'] = f"/lab-api/results/{report['id']}/report.json"
    return report
