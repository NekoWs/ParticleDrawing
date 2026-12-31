"""Run the NeoForge consumer outside the library build. No signing or upload tasks."""

import argparse
import os
from pathlib import Path
import subprocess
import sys

from ci_gradle import build, gradle


def verify(repo, full):
    prop = f'-PpdCiMavenRepository={repo}'
    if not full:
        # Full checks instead consume the exact staging tree produced by all shards.
        init = Path(__file__).with_name('maven-staging.init.gradle').resolve()
        result = build([*gradle('platforms/neoforge-26.3', 'neoforge'), '--daemon', '-I', str(init), prop,
                        'publishMavenPublicationToCiStagingRepository'])
        if result:
            return result
    consumer = [*gradle('tools/consumer-test', 'neoforge'), '--no-daemon', prop]
    tasks = ['check', 'exportConsumerPaths']
    if full:
        tasks.append('verifyKff')
    result = build([*consumer, *tasks])
    if result:
        return result
    subprocess.run([sys.executable, '-B', 'tools/api-audit/gate.py'], check=True)
    subprocess.run([sys.executable, '-B', 'tools/api-audit/reference.py', 'build/api-gate/stable.tsv',
                    'build/api-gate/reference.html'], check=True)
    if full:
        # The same dedicated test-server policy as ci_gradle.server. Never touch a local server.
        if os.environ.get('GITHUB_ACTIONS') != 'true':
            raise RuntimeError('For local server tests follow tools/consumer-test/README.md')
        eula = Path(os.environ['RUNNER_TEMP']) / 'pd-consumer-eula.txt'
        eula.write_text('eula=true\n', encoding='utf8')
        for mode in ('standalone', 'embedded', 'pair'):
            result = build([*consumer, 'runServer', f'-PpdConsumerMode={mode}', f'-PpdConsumerEula={eula}'])
            if result:
                return result
    return 0


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--full', action='store_true')
    options = parser.parse_args()
    sys.exit(verify(Path(os.environ['RUNNER_TEMP']) / 'pdraw-maven', options.full))
