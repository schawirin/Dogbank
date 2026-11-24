#!/usr/bin/env python3
"""Inspect or explicitly terminate only the two instances in the saved lab inventory."""
import argparse
import json
from pathlib import Path

import boto3

parser = argparse.ArgumentParser()
parser.add_argument('action', choices=['inspect', 'terminate-compute'])
parser.add_argument('--state', default=str(Path(__file__).parent / 'artifacts/aws/deployment.json'))
args = parser.parse_args()
state = json.loads(Path(args.state).read_text())
session = boto3.Session(region_name=state['region'])
if session.client('sts').get_caller_identity()['Account'] != state['account_id']:
    raise SystemExit('AWS account does not match the saved lab.')
ec2 = session.client('ec2')
identifiers = [value['id'] for value in state['resources']['instances'].values()]
instances = [item for reservation in ec2.describe_instances(InstanceIds=identifiers)['Reservations']
             for item in reservation['Instances']]
for instance in instances:
    tags = {tag['Key']: tag['Value'] for tag in instance.get('Tags', [])}
    if tags.get('project') != 'dogbank-latency' or tags.get('ts_creator') != 'pedro.schawirin@datadoghq.com':
        raise SystemExit('Refusing to act on an instance with unexpected ownership tags.')
    print(instance['InstanceId'], instance['State']['Name'], instance['InstanceType'], tags)
if args.action == 'terminate-compute':
    ec2.terminate_instances(InstanceIds=identifiers)
    print('Termination requested. S3 results and tagged support resources are preserved.')
