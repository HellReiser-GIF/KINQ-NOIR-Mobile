#!/usr/bin/env python3
"""Generate metadata only for the isolated physical-device QA endpoint."""
import datetime, hashlib, json, pathlib, sys
root = pathlib.Path(sys.argv[1])
tag = 'v1.3.2'
prefix = f'https://raw.githubusercontent.com/HellReiser-GIF/KINQ-NOIR-Mobile/qa-phone-updater-e2e/qa-stage/{tag}'
folder = root / tag
apk = folder / 'KINQ-NOIR-Mobile-1.3.2.apk'
def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()
manifest = folder / 'SHA256SUMS.txt'
manifest.write_text(f'{sha(apk)}  {apk.name}\n', encoding='ascii', newline='\n')
def asset(path):
    return {'name': path.name, 'state': 'uploaded', 'size': path.stat().st_size,
            'digest': f'sha256:{sha(path)}', 'browser_download_url': f'{prefix}/{path.name}'}
record = {'tag_name': tag, 'draft': False, 'prerelease': False,
          'published_at': datetime.datetime.now(datetime.timezone.utc).isoformat().replace('+00:00', 'Z'),
          'assets': [asset(apk), asset(manifest)]}
(root / 'catalog.json').write_text(json.dumps([record], separators=(',', ':'))+'\n', encoding='utf-8')
