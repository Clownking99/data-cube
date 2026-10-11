"""Synthetic lockfile admission controls; does not inspect a real checkout or run Gradle."""
import argparse,importlib.util,json,uuid
from pathlib import Path
p=Path(__file__).absolute().with_name('evidence_tools.py')
s=importlib.util.spec_from_file_location('e',p);e=importlib.util.module_from_spec(s);s.loader.exec_module(e)
parser=argparse.ArgumentParser();parser.add_argument('--out',required=True);args=parser.parse_args()
out=e.admitted_path(args.out);e.no_links(out);out.mkdir(exist_ok=False);repo=out/('synthetic-'+uuid.uuid4().hex);repo.mkdir()
lock=repo/'gradle.lockfile';lock.write_bytes(b'fixed synthetic dependency bytes\n')
before=e.snapshot(str(repo),['gradle.lockfile'],'0'*40,[]);assert e.disk_inventory(repo)=={'gradle.lockfile'}
cases=[dict(name='lock explicitly admitted',passed=True)]
lock.write_bytes(b'changed synthetic dependency bytes\n');after=e.snapshot(str(repo),['gradle.lockfile'],'0'*40,[])
try:e.verify(before,after)
except e.Refusal as error:assert str(error)=='INPUT_CHANGED';cases.append(dict(name='lock byte change refused',passed=True,refusal=str(error)))
else:raise RuntimeError('LOCK_CHANGE_NOT_REFUSED')
try:e.snapshot(str(repo),[],'0'*40,[])
except e.Refusal as error:assert str(error)=='EMPTY_INPUTS';cases.append(dict(name='omitted sole lock refused',passed=True,refusal=str(error)))
else:raise RuntimeError('LOCK_OMISSION_NOT_REFUSED')
(repo/'README.md').write_bytes(b'only synthetic');
try:e.snapshot(str(repo),['README.md'],'0'*40,[])
except e.Refusal as error:assert str(error).startswith('INPUT_SET_MISMATCH:');cases.append(dict(name='lock omitted from nonempty inventory refused',passed=True,refusal=str(error)))
else:raise RuntimeError('LOCK_OMISSION_NOT_REFUSED')
(out/'result.json').write_text(json.dumps(dict(schema='lock-input-controls/v1',cases=cases,passed=True),indent=2),encoding='utf-8')
print('LOCK_INPUT_CONTROLS=4')
