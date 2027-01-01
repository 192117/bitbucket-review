'use strict';
// Chromium match patterns cover the host. Also check the exact origin, including its port.
function serverAccess(value) {
  if(typeof value!=='string'||!/^https:\/\/[^\s/?#@*\\]+\/?$/i.test(value))return null;
  try {
    const {hostname,origin}=new URL(value);
    if(!/^[a-z0-9._-]+$/i.test(hostname))return null;
    return {origin,origins:['https://'+hostname+'/*']};
  } catch {return null;}
}
async function selectedServer() {
  const {serverOrigin,serverBase}=await chrome.storage.local.get(['serverOrigin','serverBase']);
  const server=serverAccess(serverOrigin);
  if(!server||!await chrome.permissions.contains({origins:server.origins}))return null;
  server.base=server.origin;
  if(typeof serverBase==='string' && serverBase.startsWith(server.origin+'/') && serverBase.slice(server.origin.length+1).split('/').every(segment))
    server.base=serverBase;
  return server;
}

// Only canonical Bitbucket paths. Never open a link supplied by the dashboard payload.
function segment(value) {
  try {
    const raw=decodeURIComponent(value);
    return raw!=='.' && raw!=='..' && /^[\p{L}\p{N}~_.-]+$/u.test(raw) && encodeURIComponent(raw)===value;
  } catch {return false;}
}
function prRoute(url,server) {
  if(!server || typeof url!=='string' || !url.startsWith(server.origin+'/'))return;
  const match=new URL(url).pathname.match(/^(.*?)\/projects\/([^/]+)\/repos\/([^/]+)\/pull-requests\/([1-9]\d*)(?:\/(?:overview|diff|commits|activity|changes)(?:\/.*)?|\/)?$/);
  if(!match || ![...match[1].split('/').slice(1), match[2], match[3]].every(segment) || !Number.isSafeInteger(Number(match[4])))return;
  const base=server.origin+match[1];
  return {base,web:base+'/projects/'+match[2]+'/repos/'+match[3]+'/pull-requests/'+match[4]};
}
