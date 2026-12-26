import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';

const repo = 'HellReiser-GIF/KINQ-NOIR-Mobile';
const sha256 = bytes => createHash('sha256').update(bytes).digest('hex');
const digestPattern = /^sha256:[a-f0-9]{64}$/;
const versionPattern = /^v(?:0|[1-9]\d{0,8})\.(?:0|[1-9]\d{0,8})\.(?:0|[1-9]\d{0,8})$/;

function buildCatalog(release, expectedTag, readAsset) {
    assert(versionPattern.test(expectedTag) && expectedTag !== 'v0.0.0', 'Stable numeric tag required');
    assert(release.tag_name === expectedTag, 'GitHub release tag does not match expected stable tag');
    assert(release.draft === false && release.prerelease === false, 'Only published stable releases are eligible');
    assert(typeof release.published_at === 'string' && Number.isFinite(Date.parse(release.published_at)), 'Release publication timestamp missing/invalid');
    assert(release.html_url === `https://github.com/${repo}/releases/tag/${expectedTag}`, 'Foreign repository URL');
    assert(Array.isArray(release.assets), 'Missing asset metadata');
    const apkName = `KINQ-NOIR-Mobile-${expectedTag.slice(1)}.apk`;
    const asset = (matches, maxSize) => {
        assert(matches.length === 1, 'Expected exactly one named official asset');
        const a = matches[0];
        assert(a.state === 'uploaded', 'Release asset is not uploaded');
        assert(Number.isSafeInteger(a.size) && a.size > 0 && a.size <= maxSize, 'Asset size is invalid');
        assert(typeof a.digest === 'string' && digestPattern.test(a.digest), 'GitHub SHA256 digest missing/invalid');
        const url = `https://github.com/${repo}/releases/download/${expectedTag}/${a.name}`;
        assert(a.browser_download_url === url, 'Release asset URL is not canonical');
        const bytes = readAsset(a.name, maxSize);
        assert(bytes.length === a.size && `sha256:${sha256(bytes)}` === a.digest, 'Downloaded asset differs from official metadata');
        return { metadata: { name: a.name, state: a.state, size: a.size, browser_download_url: url, digest: a.digest }, bytes };
    };
    const apk = asset(release.assets.filter(a => a.name === apkName), 100 * 1024 * 1024);
    const manifest = asset(release.assets.filter(a => ['SHA256SUMS','SHA256SUMS.txt'].includes(a.name)), 64 * 1024);
    const shaRows = manifest.bytes.toString('utf8').split(/\r?\n/).map(line => /^([a-fA-F0-9]{64})[ \t]+\*?(.+?)\s*$/.exec(line.trimEnd())).filter(m => m && m[2] === apkName);
    assert(shaRows.length === 1 && shaRows[0][1].toLowerCase() === apk.metadata.digest.slice(7), 'Checksum manifest does not uniquely confirm APK');
    return [{
        tag_name: expectedTag, draft: false, prerelease: false, published_at: release.published_at,
        assets: [apk.metadata, manifest.metadata]
    }];
}

function selfTest() {
    const tag = 'v1.3.1';
    const name = 'KINQ-NOIR-Mobile-1.3.1.apk';
    const apk = Buffer.from('fake fixture, not a real APK');
    const sums = Buffer.from(`${sha256(apk)}  ${name}\n`);
    const make = (assetName, bytes) => ({ name: assetName, state:'uploaded', size:bytes.length,
        digest:`sha256:${sha256(bytes)}`, browser_download_url:`https://github.com/${repo}/releases/download/${tag}/${assetName}` });
    const good = {tag_name:tag,draft:false,prerelease:false,published_at:'2026-01-01T00:00:00Z',
        html_url:`https://github.com/${repo}/releases/tag/${tag}`, assets:[make(name,apk),make('SHA256SUMS.txt',sums)]};
    const reader = n => n === name ? apk : sums;
    assert.equal(buildCatalog(good,tag,reader)[0].assets[0].digest,`sha256:${sha256(apk)}`);
    for (const bad of [
        {...good,draft:true},{...good,prerelease:true},{...good,published_at:null},{...good,tag_name:'v1.4.0'},
        {...good,html_url:'https://example.com/v1.3.1'},
        {...good,assets:good.assets.slice(0,1)},
        {...good,assets:[...good.assets,good.assets[0]]},
        {...good,assets:[{...good.assets[0],digest:null},good.assets[1]]},
        {...good,assets:[{...good.assets[0],size:200*1024*1024},good.assets[1]]},
        {...good,assets:[{...good.assets[0],browser_download_url:'https://example.com/file.apk'},good.assets[1]]}
    ]) assert.throws(() => buildCatalog(bad,tag,reader));
    assert.throws(() => buildCatalog(good,tag,n => n===name ? Buffer.from('tampered') : sums));
    const wrongSums=Buffer.from(`${'a'.repeat(64)}  ${name}\n`);
    const wrongDigestMetadata={...good,assets:[good.assets[0],make('SHA256SUMS.txt',wrongSums)]};
    assert.throws(() => buildCatalog(wrongDigestMetadata,tag,n => n===name ? apk : wrongSums));
    assert.throws(() => buildCatalog(good,'v1.3.1-rc.1',reader));
    console.log('Stable catalog generator: 14 checks passed');
}

if (process.argv[2] === '--self-test') selfTest();
else {
    const [jsonFile, tag, assetDir] = process.argv.slice(2);
    assert(jsonFile && tag && assetDir && process.argv.length === 5, 'Usage: node qa/android/generate-stable-release-catalog.mjs RELEASE_JSON EXPECTED_TAG ASSET_DIR');
    assert(statSync(jsonFile).size <= 2 * 1024 * 1024, 'Release metadata too large');
    const row = JSON.parse(readFileSync(jsonFile, 'utf8').replace(/^\uFEFF/, ''));
    const catalog = buildCatalog(row, tag, (name,max) => {
        const path = join(assetDir,name);
        assert(statSync(path).isFile() && statSync(path).size <= max, 'Missing or oversized local asset');
        return readFileSync(path);
    });
    process.stdout.write(JSON.stringify(catalog, null, 2) + '\n');
}
