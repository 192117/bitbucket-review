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
  const {serverOrigin}=await chrome.storage.local.get('serverOrigin');
  const server=serverAccess(serverOrigin);
  return server && await chrome.permissions.contains({origins:server.origins}) ? server : null;
}
