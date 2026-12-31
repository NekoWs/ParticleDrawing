"""Compare staged NeoForge 26.3 with a pinned release and run an unchanged caller."""
import argparse
import hashlib
import os
from pathlib import Path
import subprocess
import sys
import tempfile
from urllib.request import urlopen

from compare import ABSTRACT, STATIC, incompatibility, public_candidate
from scan import HERE, PREFIX, family, rows, scan

VERSION = '1.0.43-BETA'
ARTIFACT = 'particledrawing-neoforge-26.3'
URL = f'https://repo.maven.apache.org/maven2/work/nekow/{ARTIFACT}/{VERSION}/{ARTIFACT}-{VERSION}.jar'
SHA256 = '84f3207e1636f041171fc2e6c15d3f43f1ea074ccc19e8a65b9bd929d029bc98'
ADDITIONS = HERE / 'additions.tsv'


def baseline(path):
    if path is None:
        with urlopen(URL, timeout=60) as response:
            data = response.read(16 * 1024 * 1024)
    else:
        data = path.read_bytes()
    if hashlib.sha256(data).hexdigest() != SHA256:
        raise ValueError('Published baseline digest mismatch')
    return data


def guarded(row):
    package, _, owner = row[3].removeprefix(PREFIX).rpartition('/')
    if package == 'api':
        if owner.split('$')[0] in {'EffectRegistry', 'EffectCallbacks', 'EffectVarStore', 'ParticleRuntime'}:
            return False
        return not (owner == 'ParticleManager' and row[5] == 'getEngine')
    if package == 'platform':
        return owner == 'VectorInteropKt'
    # Protect the public value types used by documented calls, not engine implementations.
    if package in {'math', 'pointset', 'core/easing'}:
        return True
    return owner.split('$')[0] in {
        'animation': {'ParticleAnimation', 'TrackPr', 'UvData', 'AnimCamera', 'AnimKeyframe', 'AnimParticle',
                      'AnimTrack', 'AudioAsset', 'Entrance', 'FunctionObject', 'FunctionVar', 'TextChar', 'TextObject'},
        'animation/morph': {'MorphOptions', 'MorphSpace', 'MorphPath', 'MorphAllocation', 'MorphEasing', 'MorphWobble'},
        'animation/recipe': {'RecipeCollision', 'ParticleEntityQuery', 'ParticleProbe', 'RecipeSegmentImpulse',
                             'ParticleComposition', 'ParticleEmitterBlock', 'ComposeFigure'},
        'light': {'LightShape', 'LightFalloff'},
    }.get(package, ())


def signatures(out, name):
    all_rows = {}
    for r in rows(out / 'jvm.tsv'):
        if r[0] != name:
            continue
        row = ['-', *r]
        all_rows[tuple(row[3:7])] = row
    result = {key: row for key, row in all_rows.items() if guarded(row) and public_candidate(row, all_rows)}
    # A Kotlin file containing only internal helpers still gets a public file facade.
    exposed = {r[3] for r in result.values() if r[4] != 'class'}
    result = {k: r for k, r in result.items() if r[8] != 'FACADE' or r[3] in exposed}
    for row in result.values():
        row[0] = family(row[2], row[3].removeprefix(PREFIX).rpartition('/')[0])
    if not result:
        raise ValueError(f'No public signatures found in {name}')
    return result


def check(previous, current, additions):
    if previous.keys() & additions.keys():
        raise ValueError('Reviewed additions overlap the published baseline')
    errors = []
    for key, row in (previous | additions).items():
        reason = incompatibility(row, current.get(key))
        if reason:
            errors.append(f'{reason}: {" ".join(key)}')
    # Adding a required method to a user-implemented interface breaks existing implementors.
    for key in current.keys() - previous.keys():
        owner, kind, name, desc = key
        access = int(current[key][7])
        owner_key = (owner, 'class', '-', '-')
        if (kind == 'method' and access & ABSTRACT and not access & STATIC and
                (owner_key in previous or (owner_key in additions and key not in additions))):
            errors.append(f'new abstract member: {owner}.{name}{desc}')
    if errors:
        raise ValueError('\n'.join(sorted(errors)))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--previous', type=Path, help='Local copy of the pinned published JAR')
    parser.add_argument('--paths', type=Path, default=Path('tools/consumer-test/build/audit'))
    parser.add_argument('--out', type=Path, default=Path('build/api-gate'))
    parser.add_argument('--update-baseline', action='store_true', help='Record additive signatures for review')
    args = parser.parse_args()
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    old = out / 'baseline.jar'
    old.write_bytes(baseline(args.previous))
    os.environ['PD_AUDIT_TOOLS'] = str(args.paths / 'tools.cp')
    current = Path((args.paths / 'current.cp').read_text(encoding='utf8').strip())
    host = (args.paths / 'host.cp').read_text(encoding='utf8').strip()
    scan(out, [old, current], jvm_only=True)
    before, after = signatures(out, old.name), signatures(out, current.name)
    extra = {tuple(r[:4]): ['-', '-', '-', *r] for r in rows(ADDITIONS)}
    check(before, after, extra)
    added = sorted(after.keys() - before.keys())
    delta = ''.join('\t'.join(after[key][3:8]) + '\n' for key in added)
    if args.update_baseline:
        ADDITIONS.write_text(delta, encoding='utf8', newline='\n')
    elif ADDITIONS.read_text(encoding='utf8') != delta:
        raise ValueError('Unreviewed public API changes; review --update-baseline diff')
    with (out / 'stable.tsv').open('w', encoding='utf8') as stream:
        for key in sorted(after):
            print(*after[key], sep='\t', file=stream)
    print(f'{len(before)} published signatures, {len(added)} additions, {len(after)} checked', flush=True)
    with tempfile.TemporaryDirectory(dir=out) as tmp:
        caller = Path(tmp) / 'caller.jar'
        for task, jar in [('freeze', old), ('check', current)]:
            cp = Path(tmp) / f'{task}.cp'
            cp.write_text(str(jar) + os.pathsep + host, encoding='utf8')
            subprocess.run([sys.executable, '-B', HERE / 'legacy.py', task, cp, caller], check=True)


if __name__ == '__main__':
    main()
