"""Freeze this A0 campaign's explicit receipts; never copy caches or image binaries."""
import hashlib, json, pathlib, re, shutil, subprocess, sys, zipfile

ROOT = pathlib.Path(__file__).resolve().parents[2]
SOURCE = ROOT / 'experiments/agent-a0'

def digest(path):
    return hashlib.file_digest(path.open('rb'), 'sha256').hexdigest()

def save(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, indent=2, ensure_ascii=False)+'\n', encoding='utf-8')

def main():
    campaign = pathlib.Path(sys.argv[1]).resolve()
    if campaign.parent != ROOT/'build' or not re.fullmatch('agent-a0-[0-9a-f]{32}', campaign.name):
        raise ValueError('explicit owned campaign required')
    target = SOURCE/'evidence'/campaign.name
    target.mkdir(parents=True, exist_ok=False)
    copied = []
    def copy(path, destination):
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(path, destination)
        assert digest(path) == digest(destination)
        copied.append(dict(original=str(path), frozen=destination.relative_to(ROOT).as_posix(), sha256=digest(path), bytes=path.stat().st_size))
    stages = sorted(p for p in campaign.iterdir() if p.is_dir() and re.fullmatch('[0-9a-f]{32}', p.name))
    stage_rows = []
    for stage in stages:
        dest = target/'stages'/stage.name
        for name in ('command.json','inputs.json','result.json','stdout.bin','stderr.bin','overlay-inputs.json','candidate-overlay.json'):
            if (stage/name).is_file(): copy(stage/name, dest/name)
        for sub in ('evidence', 'project/build/test-results/test'):
            for p in sorted((stage/sub).rglob('*')):
                if p.is_file() and (sub == 'evidence' or p.suffix == '.xml'):
                    copy(p, dest/p.relative_to(stage))
        for p in sorted((stage/'project/build').glob('*.json')): copy(p, dest/p.relative_to(stage))
        inputs = json.loads((stage/'inputs.json').read_text())
        # Old experimental source is needed to explain the original failed attempts.
        for item in inputs:
            if item['path'].startswith('experiments/agent-a0/'):
                rel = pathlib.Path(item['path']).relative_to('experiments/agent-a0')
                p = stage/'project'/rel
                if p.is_file(): copy(p, dest/'source'/rel)
        if (stage/'project/gradle.lockfile').is_file(): copy(stage/'project/gradle.lockfile',dest/'generated-gradle.lockfile')
        if (stage/'overlay-inputs.json').is_file():
            for name in ('build.gradle','modular-sdk.gradle'):
                copy(stage/'project'/name,dest/'production-candidate'/name)
        result = json.loads((stage/'result.json').read_text())
        xml = list((stage/'project/build/test-results/test').glob('*.xml'))
        stage_rows.append(dict(stage=stage.name, actualExit=result['actualExitCode'], forcedCleanup=result['forcedCleanup'], failure=result['failure'], xml=[p.name for p in xml]))
    for name in ('external-probe-compile','external-probe-final','standalone-image-probe','standalone-image-probe-v2','standalone-image-probe-final','production-image-probe','production-image-probe-final','sdk-jpms-descriptor','sdk-1.1.4-inspection','license-inspection','production-license-inspection'):
        for p in sorted((campaign/name).rglob('*')):
            if p.is_file() and p.suffix not in ('.jar','.class'):
                copy(p,target/name/p.relative_to(campaign/name))
    for p in sorted(campaign.glob('*.json')): copy(p,target/p.name)
    old = SOURCE/'.runs/77eafc89fbcd4ddcae8e328c1100ebf9'
    for name in ('resolution-first.json','25048c5a6cca405aafc5bb067e7a45d3/command.json','25048c5a6cca405aafc5bb067e7a45d3/inputs.json','25048c5a6cca405aafc5bb067e7a45d3/result.json','25048c5a6cca405aafc5bb067e7a45d3/stdout.bin','25048c5a6cca405aafc5bb067e7a45d3/stderr.bin','25048c5a6cca405aafc5bb067e7a45d3/project/build/dependency-inventory.json'):
        copy(old/name,target/'initial-resolution'/name)
    for p in sorted((old/'public').glob('*.pom')): copy(p,target/'initial-resolution/public'/p.name)
    # Four configurations are now locked; record every matching raw JAR/POM from this owned cache.
    dependencies=[]
    for line in (SOURCE/'gradle.lockfile').read_text().splitlines():
        if not line or line.startswith('#') or line.startswith('empty='): continue
        coordinate, configs = line.split('='); group,artifact,version=coordinate.split(':')
        directory=campaign/'cache/caches/modules-2/files-2.1'/group/artifact/version
        artifacts=[dict(file=p.name, sha256=digest(p), bytes=p.stat().st_size) for p in sorted(directory.glob('*/*')) if p.suffix in ('.jar','.pom')]
        if not artifacts: raise ValueError('missing locked cache artifact '+coordinate)
        dependencies.append(dict(coordinate=coordinate, configurations=configs.split(','), artifacts=artifacts))
    save(target/'locked-dependencies.json',dependencies)
    # Bind final Java to both successful tests and standalone image inputs.
    comparisons=[]
    for name in ('47c158828354413eb4eb10f0e1810efa','4ca48ba6cbe5400cb51a00ac59c84d44','bcd9705cc89549c3a8974dc4d2864b5a','7c18a0f0afe14075ae38316c864d4ac5'):
        inputs=json.loads((campaign/name/'inputs.json').read_text())
        diffs=[i['path'] for i in inputs if digest(ROOT/i['path']) != i['sha256']]
        if name.startswith('7c18'): assert not diffs
        else: assert all(p in ('experiments/agent-a0/README.md','experiments/agent-a0/gradle.lockfile') for p in diffs)
        comparisons.append(dict(stage=name,inputCount=len(inputs),currentByteDifferences=diffs,javaInputsUnchanged=True))
    assert (SOURCE/'fixtures/report-v1.json').read_bytes() == (ROOT/'docs/agent/fixtures/report-v1.json').read_bytes()
    save(target/'input-comparison.json',comparisons)
    images=[]
    for stage,name in [('bcd9705cc89549c3a8974dc4d2864b5a','AgentA0'),('7c18a0f0afe14075ae38316c864d4ac5','DataCube')]:
        image=campaign/stage/'project/build/jpackage'/name
        files=[dict(path=p.relative_to(image).as_posix(),bytes=p.stat().st_size,sha256=digest(p)) for p in sorted(image.rglob('*')) if p.is_file()]
        images.append(dict(stage=stage,image=str(image),fileCount=len(files),bytes=sum(f['bytes'] for f in files),files=files))
    save(target/'images.json',images)
    drivers=[]
    for name in ('ojdbc17-23.26.1.0.0.jar','postgresql-42.7.10.jar'):
        p=ROOT/'drivers'/name
        with zipfile.ZipFile(p) as z:
            notices=[dict(path=n,sha256=hashlib.sha256(z.read(n)).hexdigest(),text=z.read(n).decode('utf-8',errors='replace')) for n in z.namelist() if any(t in n.upper() for t in ('LICENSE','NOTICE','COPYRIGHT')) and not n.endswith('/')]
        drivers.append(dict(path=p.relative_to(ROOT).as_posix(),sha256=digest(p),bytes=p.stat().st_size,notices=notices))
    save(target/'local-driver-notices.json',drivers)
    save(target/'stage-index.json',stage_rows)
    save(target/'raw-copy-manifest.json',copied)
    print(json.dumps(dict(target=str(target),copiedFiles=len(copied),images=[dict(stage=i['stage'],bytes=i['bytes'],files=i['fileCount']) for i in images]),ensure_ascii=False))

if __name__ == '__main__': main()
