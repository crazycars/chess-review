"""Read-only listing gate. Signing/build verification is performed separately by release.ps1."""
import json
from pathlib import Path
import sys

root = Path(__file__).resolve().parent
data = json.loads((root / 'release-metadata.json').read_text(encoding='utf-8'))
required = ['operatorName', 'contactEmail', 'privacyPolicyUrl', 'appFilingNumber',
            'correspondingSourceUrl', 'sourceRevision']
missing = [name for name in required if not str(data.get(name, '')).strip()]
for name in ['privacyPolicyUrl', 'correspondingSourceUrl']:
    if data.get(name) and not str(data[name]).startswith('https://'):
        missing.append(name + ': HTTPS required')
if data.get('contactEmail') and '@' not in str(data['contactEmail']):
    missing.append('contactEmail: invalid')
filing = str(data.get('appFilingNumber', '')).strip()
if filing in ('', '未备案', 'pending', 'N/A', 'n/a', 'none', 'None'):
    if 'appFilingNumber' not in missing:
        missing.append('appFilingNumber')
for name in ['aiServiceRequirementsReviewed', 'storeListingReviewed']:
    if data.get(name) is not True:
        missing.append(name)
print(json.dumps({'ready_for_store_submission': not missing, 'pending': missing}, ensure_ascii=False, indent=2))
sys.exit(1 if missing else 0)
