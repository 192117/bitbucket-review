import * as v from 'vscode';
import type { Access, AgentSession } from './model';
import { startMcp } from './mcp';

const modes = { read: 'Только чтение', drafts: 'Черновики', publish: 'Публикация с подтверждением' };

export class Agents {
  private endpoint?: Awaited<ReturnType<typeof startMcp>>;
  private changes = new v.EventEmitter<void>();
  private status = v.window.createStatusBarItem(v.StatusBarAlignment.Left, 5);
  private level?: Access;
  get access() { return this.level; }

  constructor(ctx: v.ExtensionContext) {
    ctx.subscriptions.push({ dispose: () => this.stop() }, this.changes, this.status);
    this.status.command = 'bbr.agent';
    if (v.lm?.registerMcpServerDefinitionProvider && v.McpHttpServerDefinition) {
      ctx.subscriptions.push(v.lm.registerMcpServerDefinitionProvider('bbr.mcp', {
        onDidChangeMcpServerDefinitions: this.changes.event,
        provideMcpServerDefinitions: () => this.endpoint ? [new v.McpHttpServerDefinition(
          'Bitbucket Review', v.Uri.parse(this.endpoint.url),
          { Authorization: 'Bearer ' + this.endpoint.token }, this.level)] : []
      }));
    }
  }

  stop() {
    this.level = undefined;
    this.endpoint?.dispose();
    this.endpoint = undefined;
    this.status.hide();
    this.changes.fire();
  }

  async configure(session: AgentSession, write: boolean) {
    const options = [
      { label: modes.read, key: 'read', description: 'PR, диффы и открытые обсуждения' },
      { label: modes.drafts, key: 'drafts', description: 'Также читать и сохранять черновики в Bitbucket' },
      { label: modes.publish, key: 'publish', description: 'Также запрашивать отправку ревью' }
    ];
    if (this.endpoint) options.push(
      { label: 'Скопировать конфигурацию Codex', key: 'toml', description: 'TOML · содержит временный ключ' },
      { label: 'Скопировать конфигурацию MCP', key: 'json', description: 'JSON · содержит временный ключ' },
      { label: 'Выключить', key: 'off', description: 'Остановить сервер и отозвать ключ' });
    const pick = await v.window.showQuickPick(options, {
      title: 'Bitbucket Review · MCP · ' + (this.level ? modes[this.level] : 'Выключен'),
      placeHolder: 'Доступ к подключённому репозиторию до закрытия окна'
    });
    if (!pick) return;
    if (pick.key === 'toml' || pick.key === 'json') {
      if (!this.endpoint) return;
      const {url,token} = this.endpoint;
      const headers = { Authorization: 'Bearer ' + token };
      await v.env.clipboard.writeText(pick.key === 'toml' ?
        '[mcp_servers.bitbucket_review]\nurl = "' + url + '"\nhttp_headers = { Authorization = "' + headers.Authorization + '" }\n' :
        JSON.stringify({servers: {bitbucket_review: {type: 'http', url, headers}}}, null, 2));
      void v.window.showInformationMessage('Временный ключ MCP скопирован. Не добавляйте его в Git или переписку.');
      return;
    }
    if (!write && (pick.key === 'drafts' || pick.key === 'publish'))
      throw new Error('Включите «Разрешения на запись» в панели обсуждений.');
    if (pick.key === this.level) return;
    this.stop();
    if (pick.key === 'off') return;
    this.endpoint = await startMcp(session);
    this.level = pick.key as Access;
    this.status.text = '$(hubot) Bitbucket MCP · ' + modes[this.level];
    this.status.tooltip = 'Скопировать настройки клиента, изменить доступ или выключить MCP';
    this.status.show();
    this.changes.fire();
  }
}
