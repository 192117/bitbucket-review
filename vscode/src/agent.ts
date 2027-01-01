import * as v from 'vscode';
import type { Bitbucket } from './api';
import { Catalog, type Scope } from './catalog';
import type { Access, AgentSession } from './model';
import { startMcp } from './mcp';
import { validPart } from './review';

const modes = { read: 'Только чтение', drafts: 'Черновики', publish: 'Публикация с подтверждением' };
const scopeLabel = (scope: Scope) => scope === 'current' ? 'Подключённый репозиторий' :
  scope === 'all' ? 'Все доступные репозитории' : 'Проекты ' + scope.join(', ');

async function chooseScope(api: Bitbucket, scope: Scope): Promise<Scope | undefined> {
  const { project, repo, base, login } = api.connection;
  const pick = await v.window.showQuickPick([
    { key: 'current', label: scopeLabel('current'), description: project + '/' + repo },
    { key: 'projects', label: 'Выбранные проекты', description: 'Ключи проектов через запятую' },
    { key: 'all', label: scopeLabel('all'), description: login + ' · ' + base }
  ], { title: 'Bitbucket Review · Область доступа MCP', placeHolder: 'При смене области действующий ключ отзывается' });
  if (!pick) return;
  if (pick.key !== 'projects') return pick.key === 'all' ? 'all' : 'current';
  const keys = (value: string) => value.split(',').map(key => key.trim());
  const value = await v.window.showInputBox({
    title: 'Bitbucket Review · Выбранные проекты', value: Array.isArray(scope) ? scope.join(', ') : project,
    prompt: 'Доступ ко всем репозиториям только в указанных проектах', placeHolder: 'TEAM, CORE',
    validateInput: value => keys(value).every(k => validPart(k) && k.length <= 128) ? undefined : 'Укажите ключи проектов через запятую.'
  });
  if (value) return [...new Set(keys(value))];
}

export class Agents {
  private endpoint?: Awaited<ReturnType<typeof startMcp>>;
  private changes = new v.EventEmitter<void>();
  private status = v.window.createStatusBarItem(v.StatusBarAlignment.Left, 5);
  private level?: Access;
  private scope: Scope = 'current';
  catalog?: Catalog;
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
    this.scope = 'current';
    this.catalog = undefined;
    this.endpoint?.dispose();
    this.endpoint = undefined;
    this.status.hide();
    this.changes.fire();
  }

  async configure(api: Bitbucket, write: boolean, session: (catalog: Catalog) => AgentSession): Promise<void> {
    const options = [
      { label: modes.read, key: 'read', description: 'PR, диффы и открытые обсуждения' },
      { label: modes.drafts, key: 'drafts', description: 'Также читать и сохранять черновики в Bitbucket' },
      { label: modes.publish, key: 'publish', description: 'Также запрашивать отправку ревью' },
      { label: 'Область доступа', key: 'scope', description: scopeLabel(this.scope) }
    ];
    if (this.endpoint) options.push(
      { label: 'Скопировать конфигурацию Codex', key: 'toml', description: 'TOML · содержит временный ключ' },
      { label: 'Скопировать конфигурацию MCP', key: 'json', description: 'JSON · содержит временный ключ' },
      { label: 'Выключить', key: 'off', description: 'Остановить сервер и отозвать ключ' });
    const pick = await v.window.showQuickPick(options, {
      title: 'Bitbucket Review · MCP · ' + (this.level ? modes[this.level] : 'Выключен'),
      placeHolder: scopeLabel(this.scope) + ' · до выключения MCP или закрытия окна'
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
    if (pick.key === 'off') return this.stop();
    let scope = this.scope;
    if (pick.key === 'scope') {
      const next = await chooseScope(api, scope);
      if (!next) return;
      if (!this.level) {
        this.scope = next;
        return this.configure(api, write, session);
      }
      if (JSON.stringify(next) === JSON.stringify(scope)) return;
      scope = next;
    } else if (pick.key === this.level) return;
    const level = pick.key === 'scope' ? this.level! : pick.key as Access;
    if (!write && level !== 'read')
      throw new Error('Включите «Разрешения на запись» в панели обсуждений.');
    if (scope !== 'current' && level !== 'read') {
      const { login, base } = api.connection;
      const accepted = await v.window.showWarningMessage('Разрешить агенту запись за пределами подключённого репозитория?', {
        modal: true, detail: login + ' · ' + base + '\n' + scopeLabel(scope) + '\n\n' +
          'Агент сможет читать и сохранять личные черновики во всей выбранной области.' +
          (level === 'publish' ? ' Каждый запрос на публикацию потребует подтверждения.' : '')
      }, 'Разрешить');
      if (!accepted) return;
    }
    const replacing = !!this.endpoint;
    this.stop();
    const catalog = new Catalog(api, scope);
    this.endpoint = await startMcp(session(catalog));
    this.catalog = catalog;
    this.scope = scope;
    this.level = level;
    this.status.text = '$(hubot) Bitbucket MCP · ' + modes[this.level];
    this.status.tooltip = scopeLabel(scope) + '\nСкопировать настройки клиента, изменить доступ или выключить MCP';
    this.status.show();
    this.changes.fire();
    if (replacing) void v.window.showInformationMessage('Ключ MCP изменился. Если настраивали клиент вручную, скопируйте конфигурацию заново.');
  }
}
