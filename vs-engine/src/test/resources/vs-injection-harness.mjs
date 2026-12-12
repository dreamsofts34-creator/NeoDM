// B11 (CP-VS-6) node harness for VS_SNIFFER_INJECTION_JS.
//
// The injection script is a Kotlin raw string in VsSnifferEngine.kt —
// it cannot run under a JVM test (no JS engine on the classpath), so
// this harness extracts it verbatim and runs it in a node `vm`
// context against a fake browser (document / performance /
// XMLHttpRequest / MutationObserver / the VsSniffer bridge).
//
// Run from the repo root:
//   node vs-engine/src/test/resources/vs-injection-harness.mjs
// Exit 0 when every check passes, 1 otherwise (failures listed).
// No network, no WebView — the fake transport is in-process.
//
// The extraction is verbatim: the Kotlin raw string holds the JS
// literally (no `${` interpolation exists in it — the harness
// asserts that, so a future `${` cannot silently change what the
// harness runs vs what ships).

import { readFileSync } from 'node:fs';
import vm from 'node:vm';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const KT = path.join(HERE, '..', '..', 'main', 'java', 'com', 'dreamsofts', 'neodm', 'vsengine', 'VsSnifferEngine.kt');

const src = readFileSync(KT, 'utf8');
const MARK = 'const val VS_SNIFFER_INJECTION_JS = """';
const start = src.indexOf(MARK);
if (start < 0) throw new Error('VS_SNIFFER_INJECTION_JS not found in VsSnifferEngine.kt');
const bodyStart = start + MARK.length;
const bodyEnd = src.indexOf('"""', bodyStart);
if (bodyEnd < 0) throw new Error('unterminated VS_SNIFFER_INJECTION_JS raw string');
const JS = src.slice(bodyStart, bodyEnd);
if (JS.includes('${')) throw new Error('injection JS contains ${ — Kotlin would interpolate it; harness extraction is unsafe');

// Compiling is the `node --check` equivalent for the shipped script.
new vm.Script(JS, { filename: 'vs-injection.js' });

const failures = [];
let passed = 0;
function check(name, cond, detail = '') {
    if (cond) {
        passed++;
        console.log(`ok - ${name}`);
    } else {
        failures.push(name);
        console.log(`FAIL - ${name}${detail ? ` (${detail})` : ''}`);
    }
}
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

// -- Fake browser ----------------------------------------------------------

function makeVideo(src) {
    return {
        tagName: 'VIDEO',
        currentSrc: src,
        src,
        getAttribute: (name) => (name === 'poster' ? '' : null),
        querySelectorAll: () => [],
    };
}

function makeShadowRoot(videos) {
    return {
        querySelector: () => null,
        querySelectorAll: (sel) => {
            if (sel === 'video') return videos;
            if (sel === '*') return videos;
            return [];
        },
        scripts: undefined,
        title: undefined,
    };
}

/**
 * One fresh browser per check: a document (videos / scripts /
 * performance entries), the VsSniffer bridge recorder, and the
 * vm context the injection script runs in.
 */
function install({ videos = [], scripts = [], entries = [], allElements = null } = {}) {
    const bridge = { mediaFound: [], mediaBody: [], blobFound: [], pageFetch: [] };
    const setBufferCalls = [];
    let bufferSize = 250; // the platform default the fix raises
    const performance = {
        getEntriesByType: (type) => {
            if (type !== 'resource') return [];
            // The buffer evicts the EARLIEST entries first.
            return entries.slice(-bufferSize);
        },
        setResourceTimingBufferSize: (n) => {
            setBufferCalls.push(n);
            bufferSize = n;
        },
    };
    const listeners = {};
    const document = {
        title: 'Test Page',
        documentElement: {},
        body: {},
        querySelector: () => null,
        querySelectorAll: (sel) => {
            if (sel === 'video') return videos;
            if (sel === 'iframe') return [];
            if (sel === '*') return allElements ?? videos;
            return [];
        },
        scripts,
        addEventListener: (type) => {
            listeners[type] = true;
        },
    };

    class FakeXHR {
        constructor() {
            this.__listeners = {};
            this.responseType = '';
            this.response = null;
            this.responseText = '';
            this.responseURL = '';
            this.__headers = {};
        }
        open(_method, _url) {}
        send() {}
        addEventListener(type, fn) {
            (this.__listeners[type] ??= []).push(fn);
        }
        getResponseHeader(name) {
            return this.__headers[name.toLowerCase()] ?? '';
        }
        dispatchLoad() {
            for (const fn of this.__listeners.load ?? []) fn.call(this);
        }
    }

    class FakeMutationObserver {
        constructor(_cb) {}
        observe() {}
        disconnect() {}
    }

    const sandbox = {
        document,
        performance,
        XMLHttpRequest: FakeXHR,
        MutationObserver: FakeMutationObserver,
        fetch: undefined,
        WebSocket: undefined,
        URL,
        TextDecoder,
        WeakSet,
        Set,
        Map,
        Proxy,
        Reflect,
        setTimeout,
        clearTimeout,
        console,
        VsSniffer: {
            onMediaFound: (url, title, poster, hint) =>
                bridge.mediaFound.push({ url, title, poster, hint }),
            onMediaBody: (url, body, mime) => bridge.mediaBody.push({ url, body, mime }),
            onBlobMediaFound: (url, title, poster) => bridge.blobFound.push({ url, title, poster }),
            onPageFetchResult: (id, ok, body, finalUrl) =>
                bridge.pageFetch.push({ id, ok, body, finalUrl }),
        },
    };
    sandbox.window = sandbox;
    // The page URL the script resolves relative URLs against.
    sandbox.window.location = { href: 'https://play.example.org/watch/ep1' };
    const ctx = vm.createContext(sandbox);
    vm.runInContext(JS, ctx, { filename: 'vs-injection.js' });
    return {
        sandbox,
        ctx,
        bridge,
        setBufferCalls,
        document,
        FakeXHR,
        reinstall: () => vm.runInContext(JS, ctx, { filename: 'vs-injection.js' }),
    };
}

// -- Checks ----------------------------------------------------------------

async function main() {
    // 1. P1-5: XHR responseType='json' whose response contains an
    // .m3u8 URL is forwarded via onMediaBody (the old hook read
    // responseText, which is empty by spec for 'json').
    {
        const env = install();
        const xhr = new env.FakeXHR();
        xhr.open('GET', 'https://cdn.example.org/api/config');
        xhr.responseType = 'json';
        xhr.response = { config: 'https://cdn.example.org/video/list.m3u8' };
        xhr.responseText = ''; // per spec: empty for responseType 'json'
        xhr.responseURL = 'https://cdn.example.org/api/config';
        xhr.__headers = { 'content-type': 'application/json' };
        xhr.send();
        xhr.dispatchLoad();
        await sleep(10);
        check(
            "xhr json body forwarded via onMediaBody",
            env.bridge.mediaBody.length === 1 &&
                env.bridge.mediaBody[0].url === 'https://cdn.example.org/api/config' &&
                env.bridge.mediaBody[0].body.includes('https://cdn.example.org/video/list.m3u8') &&
                env.bridge.mediaBody[0].mime === 'application/json',
            JSON.stringify(env.bridge.mediaBody),
        );
    }

    // 2. P1-5 negative control: a JSON body over the 262,144-char
    // small-body bound is NOT forwarded (video bytes / huge configs
    // never cross the bridge).
    {
        const env = install();
        const xhr = new env.FakeXHR();
        xhr.open('GET', 'https://cdn.example.org/api/big');
        xhr.responseType = 'json';
        xhr.response = { data: 'x'.repeat(300_000) };
        xhr.responseText = '';
        xhr.responseURL = 'https://cdn.example.org/api/big';
        xhr.__headers = { 'content-type': 'application/json' };
        xhr.send();
        xhr.dispatchLoad();
        await sleep(10);
        check("xhr json body over the cap is not forwarded", env.bridge.mediaBody.length === 0);
    }

    // 3. Control: the text XHR path still forwards a manifest body.
    {
        const env = install();
        const xhr = new env.FakeXHR();
        xhr.open('GET', 'https://cdn.example.org/hls/x.m3u8');
        xhr.responseType = '';
        xhr.responseText = '#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000\nseg0.ts\n';
        xhr.responseURL = 'https://cdn.example.org/hls/x.m3u8';
        xhr.__headers = { 'content-type': 'application/vnd.apple.mpegurl' };
        xhr.send();
        xhr.dispatchLoad();
        await sleep(10);
        check(
            "xhr text manifest body still forwarded",
            env.bridge.mediaBody.length === 1 &&
                env.bridge.mediaBody[0].body.startsWith('#EXTM3U'),
            JSON.stringify(env.bridge.mediaBody),
        );
    }

    // 4. P1-8: a <video> inside an open shadow root is found by the
    // DOM scan (querySelectorAll('video') never pierces the boundary).
    {
        const shadowVideo = makeVideo('https://cdn.example.org/video/clip.mp4');
        const xPlayer = { tagName: 'X-PLAYER', shadowRoot: makeShadowRoot([shadowVideo]) };
        const env = install({ videos: [], allElements: [xPlayer] });
        env.sandbox.window.__vsScanDom();
        await sleep(10);
        check(
            "shadow-root video reported after __vsScanDom",
            env.bridge.mediaFound.some((c) => c.url === 'https://cdn.example.org/video/clip.mp4'),
            JSON.stringify(env.bridge.mediaFound),
        );
    }

    // 5. P2-8: a page with 300+ performance entries still reports the
    // manifest that was entry #1 (the default ~250-entry buffer
    // evicts it before the page-finish scan without the fix).
    {
        const entries = [{ name: 'https://cdn.example.org/hls/first.m3u8' }];
        for (let i = 1; i < 300; i++) {
            entries.push({ name: `https://cdn.example.org/static/app${i}.js` });
        }
        const env = install({ entries });
        env.sandbox.window.__vsScanDom();
        await sleep(10);
        check(
            "resource-timing buffer enlarged at install",
            env.setBufferCalls.length === 1 && env.setBufferCalls[0] === 1000,
            JSON.stringify(env.setBufferCalls),
        );
        check(
            "manifest at performance entry #1 still reported",
            env.bridge.mediaFound.some((c) => c.url === 'https://cdn.example.org/hls/first.m3u8'),
            JSON.stringify(env.bridge.mediaFound),
        );
    }

    // 6. P2-8: the inline-script cap is raised (a 300,000-char
    // bundled config is scanned) but still bounded (a 1,100,000-char
    // script is skipped; the 8-match cap is unchanged behaviour).
    {
        const big300 = {
            textContent:
                'var cfg = {/*' + 'x'.repeat(300_000) + '*/ "src": "https://cdn.example.org/video/big300.m3u8" };',
        };
        const big1100 = {
            textContent:
                'var cfg = {/*' + 'x'.repeat(1_100_000) + '*/ "src": "https://cdn.example.org/video/big1100.m3u8" };',
        };
        const env = install({ scripts: [big300, big1100] });
        env.sandbox.window.__vsScanDom();
        await sleep(10);
        check(
            "300k-char inline script scanned",
            env.bridge.mediaFound.some((c) => c.url === 'https://cdn.example.org/video/big300.m3u8'),
            JSON.stringify(env.bridge.mediaFound),
        );
        check(
            "1.1m-char inline script still skipped",
            !env.bridge.mediaFound.some((c) => c.url === 'https://cdn.example.org/video/big1100.m3u8'),
            JSON.stringify(env.bridge.mediaFound),
        );
    }

    // 7. P1-7 (script side): a <video src> rejected under the old
    // lists is re-reported after a settings change — but only when
    // the host clears `seen` first (the re-injection alone does not
    // re-report it).
    {
        const fooVideo = makeVideo('https://cdn.example.org/video/clip.foo');
        const env = install({ videos: [fooVideo] });
        await sleep(10);
        check(
            "clip.foo reported on first scan",
            env.bridge.mediaFound.filter((c) => c.url === 'https://cdn.example.org/video/clip.foo').length === 1,
            JSON.stringify(env.bridge.mediaFound),
        );
        env.reinstall(); // host re-injects after a settings change
        await sleep(10);
        check(
            "re-injection alone does not re-report it",
            env.bridge.mediaFound.filter((c) => c.url === 'https://cdn.example.org/video/clip.foo').length === 1,
            JSON.stringify(env.bridge.mediaFound),
        );
        env.sandbox.window.__vsClearSeen && env.sandbox.window.__vsClearSeen();
        env.reinstall();
        await sleep(10);
        check(
            "clear + re-injection re-reports it",
            env.bridge.mediaFound.filter((c) => c.url === 'https://cdn.example.org/video/clip.foo').length === 2,
            JSON.stringify(env.bridge.mediaFound),
        );
    }

    console.log(`\n${passed} passed, ${failures.length} failed`);
    if (failures.length > 0) {
        console.log(`failures: ${failures.join(', ')}`);
        process.exit(1);
    }
    process.exit(0);
}

main();
