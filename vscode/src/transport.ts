import { X509Certificate } from 'node:crypto';
import { once } from 'node:events';
import { request } from 'node:https';
import { isIP } from 'node:net';
import { Readable } from 'node:stream';
import { checkServerIdentity, connect } from 'node:tls';

export type Transport = (url: string, options: {
  method: string; headers: Record<string, string>; body?: string; signal: AbortSignal; redirect: 'manual';
}) => Promise<Response>;

export class UntrustedCertificate extends Error {
  constructor() {
    super('Редактор не доверяет сертификату Bitbucket. Подключите репозиторий заново и проверьте сертификат.');
  }
}

// Only report known categories. Raw exceptions can contain private URLs or headers.
export function connectionError(error: unknown): Error {
  if (error instanceof UntrustedCertificate) return error;
  const outer = error as NodeJS.ErrnoException | undefined;
  const cause = outer?.cause as NodeJS.ErrnoException | undefined;
  const code = cause?.code || outer?.code || outer?.message?.match(/net::(ERR_[A-Z_]+)/)?.[1];
  if (outer?.name === 'TimeoutError' || cause?.name === 'TimeoutError' ||
      ['ETIMEDOUT', 'UND_ERR_CONNECT_TIMEOUT', 'ERR_CONNECTION_TIMED_OUT'].includes(code ?? ''))
    return new Error('Bitbucket не ответил вовремя. Проверьте VPN и прокси.');
  switch (code) {
    case 'DEPTH_ZERO_SELF_SIGNED_CERT':
    case 'SELF_SIGNED_CERT_IN_CHAIN':
    case 'UNABLE_TO_GET_ISSUER_CERT_LOCALLY':
    case 'UNABLE_TO_GET_ISSUER_CERT':
    case 'UNABLE_TO_VERIFY_LEAF_SIGNATURE':
    case 'CERT_UNTRUSTED':
    case 'ERR_CERT_AUTHORITY_INVALID':
      return new UntrustedCertificate();
    case 'ERR_TLS_CERT_ALTNAME_INVALID':
    case 'ERR_CERT_COMMON_NAME_INVALID':
      return new Error('Имя сервера не совпадает с сертификатом. Проверьте адрес Bitbucket.');
    case 'CERT_HAS_EXPIRED':
    case 'CERT_NOT_YET_VALID':
    case 'ERR_CERT_DATE_INVALID':
      return new Error('Сертификат Bitbucket сейчас недействителен. Проверьте дату и срок действия сертификата.');
    case 'ENOTFOUND':
    case 'EAI_AGAIN':
    case 'ERR_NAME_NOT_RESOLVED':
      return new Error('Не удалось определить адрес Bitbucket. Проверьте имя сервера, DNS и VPN.');
    case 'ECONNREFUSED':
    case 'ERR_CONNECTION_REFUSED':
      return new Error('Сервер отклонил подключение. Проверьте адрес и порт Bitbucket.');
    case 'EPROTO':
    case 'ERR_SSL_WRONG_VERSION_NUMBER':
      return new Error('Не удалось установить TLS-соединение. Проверьте HTTPS-порт Bitbucket и прокси.');
    default:
      return new Error('Не удалось подключиться к Bitbucket. Проверьте адрес, VPN и прокси редактора.');
  }
}

// Certificate preview only. This socket never receives a token or sends HTTP.
export async function inspectCertificate(base: string) {
  const url = new URL(base);
  const host = url.hostname.replace(/^\[|\]$/g, '');
  const socket = connect({ host, port: Number(url.port || 443), servername: isIP(host) ? undefined : host,
    rejectUnauthorized: false });
  try {
    await once(socket, 'secureConnect', { signal: AbortSignal.timeout(10000) })
      .catch(e => { throw connectionError(e); });
    const peer = socket.getPeerCertificate();
    const mismatch = checkServerIdentity(host, peer);
    if (mismatch) throw connectionError(mismatch);
    const now = Date.now();
    if (!(Date.parse(peer.valid_from) <= now && now <= Date.parse(peer.valid_to)))
      throw connectionError({ code: 'ERR_CERT_DATE_INVALID' });
    return new X509Certificate(peer.raw);
  } finally { socket.destroy(); }
}

// No shared agent or global trust changes. Verify the exact leaf as well as the hostname.
export function pinnedTransport(base: string, pem: string): Transport {
  const origin = new URL(base).origin;
  const certificate = new X509Certificate(pem);
  return (url, options) => new Promise((resolve, reject) => {
    if (new URL(url).origin !== origin || !url.startsWith('https://')) {
      reject(new Error('Unexpected origin'));
      return;
    }
    const req = request(url, {
      method: options.method, headers: options.headers, signal: options.signal,
      agent: false, ca: pem, allowPartialTrustChain: true, rejectUnauthorized: true,
      checkServerIdentity: (host, peer) => checkServerIdentity(host, peer) ||
        (peer.raw.equals(certificate.raw) ? undefined : new UntrustedCertificate())
    }, res => {
      const status = res.statusCode!;
      const headers = new Headers();
      for (let i = 0; i < res.rawHeaders.length; i += 2) headers.append(res.rawHeaders[i], res.rawHeaders[i + 1]);
      const empty = status === 204 || status === 205 || status === 304;
      if (empty) res.resume();
      resolve(new Response(empty ? null : Readable.toWeb(res), { status, headers }));
    });
    req.once('error', reject);
    req.end(options.body);
  });
}
