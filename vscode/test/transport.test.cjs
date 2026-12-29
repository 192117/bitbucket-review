const test = require('node:test');
const assert = require('node:assert/strict');
const { execFileSync } = require('node:child_process');
const { X509Certificate } = require('node:crypto');
const { once } = require('node:events');
const { mkdtempSync, readFileSync, rmSync, writeFileSync } = require('node:fs');
const { createServer } = require('node:https');
const { tmpdir } = require('node:os');
const { join } = require('node:path');
const { Bitbucket } = require('../out/api');
const { inspectCertificate, pinnedTransport, UntrustedCertificate } = require('../out/transport');

const repo = { project: 'DEV', repo: 'cart', login: 'alex' };

test('only CA errors offer trust, network failures never echo credentials or URLs', async () => {
  for (const [code, expected] of [
    ['SELF_SIGNED_CERT_IN_CHAIN', /не доверяет/], ['UNABLE_TO_VERIFY_LEAF_SIGNATURE', /не доверяет/],
    ['ENOTFOUND', /DNS/], ['ECONNREFUSED', /порт/], ['UND_ERR_CONNECT_TIMEOUT', /вовремя/],
    ['ERR_TLS_CERT_ALTNAME_INVALID', /Имя сервера/], ['CERT_HAS_EXPIRED', /срок действия/],
    ['UNKNOWN', /VPN/]
  ]) {
    const api = new Bitbucket({ ...repo, base: 'https://private.test' }, 'secret', async () => {
      const cause = Object.assign(new Error('secret'), { code });
      throw new TypeError('fetch failed at private.test', { cause });
    });
    await assert.rejects(api.list(), error => {
      assert.match(error.message, expected);
      assert.doesNotMatch(error.message, /secret|private\.test/);
      assert.equal(error instanceof UntrustedCertificate, expected.source === 'не доверяет');
      return true;
    });
  }
});

// Generate short-lived loopback certificates. No job relies on stored private keys.
function identity(dir, ip = '127.0.0.1') {
  writeFileSync(join(dir, 'req.cnf'), [
    '[req]', 'prompt = no', 'distinguished_name = dn', 'x509_extensions = ext',
    '[dn]', 'CN = localhost', '[ext]', 'subjectAltName = IP:' + ip
  ].join('\n'));
  execFileSync('openssl', ['req', '-config', 'req.cnf', '-x509', '-newkey', 'ec', '-pkeyopt',
    'ec_paramgen_curve:prime256v1', '-nodes', '-days', '1', '-keyout', 'key.pem', '-out', 'cert.pem'],
  { cwd: dir, stdio: 'pipe' });
  return { key: readFileSync(join(dir, 'key.pem')), cert: readFileSync(join(dir, 'cert.pem')) };
}

test('certificate preview sends no HTTP, trust is scoped, a different leaf stops credentials', async t => {
  const dir = mkdtempSync(join(tmpdir(), 'bb-review-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const first = identity(dir);
  const auth = [];
  const server = createServer(first, (req, res) => {
    auth.push(req.headers.authorization);
    if (auth.length === 2) res.writeHead(302, { Location: '/unexpected' });
    else res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ values: [], isLastPage: true }));
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  t.after(() => server.close());
  const base = 'https://127.0.0.1:' + server.address().port;
  const connection = { ...repo, base };
  await assert.rejects(new Bitbucket(connection, 'secret').list(), UntrustedCertificate);
  const peer = await inspectCertificate(base);
  assert.equal(peer.fingerprint256, new X509Certificate(first.cert).fingerprint256);
  assert.equal(auth.length, 0);
  const transport = pinnedTransport(base, peer.toString());
  await assert.rejects(transport('https://127.0.0.1:1/', {}), /origin/);
  const api = new Bitbucket(connection, 'secret', transport);
  assert.deepEqual(await api.list(), []);
  assert.equal(auth[0], 'Basic ' + Buffer.from('alex:secret').toString('base64'));
  await assert.rejects(api.list(), /302/);
  server.setSecureContext(identity(dir));
  await assert.rejects(api.list(), UntrustedCertificate);
  server.setSecureContext(identity(dir, '127.0.0.2'));
  await assert.rejects(inspectCertificate(base), /Имя сервера/);
  assert.equal(auth.length, 2);
});
