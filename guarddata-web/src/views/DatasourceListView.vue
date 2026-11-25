<script setup lang="ts">
/**
 * 数据源管理。
 *
 * ## 密码只进不出
 *
 * 列表里没有密码字段（后端 DTO 里就没有），只有「已配置」。
 * 编辑时密码留空 = 不改，与后端的三态语义对齐。
 */
import { computed, onMounted, reactive, ref, watch } from 'vue'
import {
  createDatasource,
  deleteDatasource,
  listDatasources,
  listTables,
  testConnection,
  updateDatasource,
} from '../api/guard'
import { errorMessage } from '../api/http'
import type { ConnectionTestResult, Datasource, DatasourceSaveRequest } from '../api/types'
import AsyncBlock from '../components/AsyncBlock.vue'
import DataTable from '../components/DataTable.vue'
import Pagination from '../components/Pagination.vue'

const allDatasources = ref<Datasource[]>([])
const loading = ref(true)
const error = ref<unknown>(null)
const query = ref('')

/** 搜索：名称、类型、连接串、用户名都能命中——人找数据源时记得哪一个都不一定。 */
const datasources = computed<Datasource[]>(() => {
  const q = query.value.trim().toLowerCase()
  if (!q) return allDatasources.value
  return allDatasources.value.filter((d) =>
    d.name.toLowerCase().includes(q)
    || d.dbType.toLowerCase().includes(q)
    || d.url.toLowerCase().includes(q)
    || (d.username ?? '').toLowerCase().includes(q),
  )
})

// ── 分页 ──
//
// 前端分页而不是服务端：数据源是配置项，数量在几十个的量级，
// 一次全量取回再做切片比每次翻页往返一次快得多，也简单得多。
// 后端目前也没有分页接口（{@code listDatasources} 返回全量数组）。
const page = ref(1)
const PAGE_SIZE = 10

const pagedDatasources = computed<Datasource[]>(() => {
  const start = (page.value - 1) * PAGE_SIZE
  return datasources.value.slice(start, start + PAGE_SIZE)
})

// 搜索变化回第一页：留在第 3 页而结果只有 1 页时会显示空白
watch(query, () => { page.value = 1 })


const editing = ref<number | null>(null)  // null = 新建
const showForm = ref(false)
const form = reactive<DatasourceSaveRequest>({
  name: '', dbType: 'MYSQL5.7', driverClass: 'com.mysql.cj.jdbc.Driver',
  url: '', username: '', password: '', enabled: true,
})
const busy = ref(false)
const notice = ref('')
const testResult = ref<ConnectionTestResult | null>(null)

/** 支持的方言。与 engine 的 SqlDialects 注册表一致。 */
const DB_TYPES = [
  { value: 'MYSQL5.7', label: 'MySQL', driver: 'com.mysql.cj.jdbc.Driver' },
  { value: 'Doris', label: 'Doris', driver: 'com.mysql.cj.jdbc.Driver' },
  { value: 'StarRocks', label: 'StarRocks', driver: 'com.mysql.cj.jdbc.Driver' },
  { value: 'POSTGRESQL', label: 'PostgreSQL', driver: 'org.postgresql.Driver' },
  // ES 不是 JDBC —— 它的"驱动类"是空的，地址填集群 HTTP 地址。
  // 后端按 dbType 分派到 HTTP 执行器，不走 JDBC 路径
  { value: 'ELASTICSEARCH', label: 'Elasticsearch（x-pack SQL）', driver: '' },
]

/**
 * 概览四格：与 iam-platform 的「用户」页同构。
 *
 * 回答的是「有哪些库、其中几个在用」——而表格回答「具体怎么连的」。
 */
const stats = computed(() => {
  const all = allDatasources.value
  const byType = new Map<string, number>()
  for (const d of all) {
    byType.set(d.dbType, (byType.get(d.dbType) ?? 0) + 1)
  }
  return {
    total: all.length,
    enabled: all.filter((d) => d.enabled).length,
    types: byType.size,
    withPassword: all.filter((d) => d.hasPassword).length,
  }
})

async function load() {
  loading.value = true
  error.value = null
  try {
    allDatasources.value = await listDatasources()
  } catch (e) {
    error.value = e
  } finally {
    loading.value = false
  }
}

onMounted(load)

function openCreate() {
  editing.value = null
  Object.assign(form, {
    name: '', dbType: 'MYSQL5.7', driverClass: 'com.mysql.cj.jdbc.Driver',
    url: '', username: '', password: '', enabled: true,
  })
  testResult.value = null
  notice.value = ''
  showForm.value = true
}

function openEdit(d: Datasource) {
  editing.value = d.id
  Object.assign(form, {
    name: d.name, dbType: d.dbType, driverClass: d.driverClass,
    url: d.url, username: d.username ?? '',
    // null = 不改密码。空串会被后端当作"清空密码"
    password: null, enabled: d.enabled,
  })
  testResult.value = null
  notice.value = ''
  showForm.value = true
}

function onDbTypeChange() {
  const t = DB_TYPES.find((x) => x.value === form.dbType)
  if (t) form.driverClass = t.driver
}

async function test() {
  busy.value = true
  notice.value = ''
  testResult.value = null
  try {
    testResult.value = await testConnection({ ...form })
  } catch (e) {
    notice.value = errorMessage(e)
  } finally {
    busy.value = false
  }
}

async function save() {
  busy.value = true
  notice.value = ''
  try {
    if (editing.value == null) {
      await createDatasource({ ...form })
    } else {
      await updateDatasource(editing.value, { ...form })
    }
    showForm.value = false
    await load()
  } catch (e) {
    notice.value = errorMessage(e)
  } finally {
    busy.value = false
  }
}

/**
 * 删除数据源。
 *
 * 后端有依赖保护（下面还有接入表时拒绝删除），但那是一道**兜底**：
 * 让人先点「确定」再收到「不能删」，等于白问一次。
 *
 * 所以这里先查一次依赖——有表就直接把原因说清楚，连确认框都不弹。
 * 查询失败时照常往下走，让后端去判（宁可多一次往返，也不要因为
 * 前端查不到就把删除按钮变成摆设）。
 */
async function remove(d: Datasource) {
  busy.value = true
  notice.value = ''
  try {
    // 先查依赖：有接入表就直接说清原因，连确认框都不弹。
    // 让人先点「确定」再收到「不能删」，等于白问一次。
    try {
      const tables = await listTables(d.id)
      if (tables.length > 0) {
        notice.value = `「${d.name}」下还有 ${tables.length} 张已接入的表`
          + `（${tables.slice(0, 3).map((t) => t.label || t.tableName).join('、')}`
          + `${tables.length > 3 ? ' 等' : ''}），请先到「检查」页移除它们再删除数据源。`
        return
      }
    } catch {
      // 依赖查询失败不阻断：让后端判，它的保护更权威
    }

    if (!window.confirm(
      `删除数据源「${d.name}」？\n\n`
      + '只删除连接配置，不会改动被监控的数据库。')) {
      return
    }

    await deleteDatasource(d.id)
    await load()
  } catch (e) {
    notice.value = errorMessage(e)
  } finally {
    // **必须放在最外层的 finally。**
    // 上面两条 return（有依赖 / 用户取消）都会跳过中间的 finally，
    // 漏掉就会让 busy 永久为 true——那会让整张表的所有操作按钮
    // 一直处于禁用态，看起来像"页面卡死了"。
    busy.value = false
  }
}
</script>

<template>
  <!--
    页头与 iam-platform 的「用户」页同构：标题与说明在左，动作在右。
  -->
  <header class="page-head">
    <div class="page-head__text">
      <h1 class="page-title">数据源</h1>
      <p class="sub">
        被监控的数据库。密码使用 AES-GCM 加密存储，保存后连密文都不回显。
      </p>
    </div>
    <div class="page-head__actions">
      <button class="act act-primary" type="button" @click="openCreate">
        新增数据源
      </button>
    </div>
  </header>

  <p v-if="notice" class="note note-danger">{{ notice }}</p>

  <!-- 概览四格 -->
  <div class="stats">
    <div class="stat">
      <span class="stat-label">数据源总数</span>
      <b class="stat-value">{{ stats.total }}</b>
      <span class="stat-meta">{{ stats.types }} 种类型</span>
    </div>
    <div class="stat">
      <span class="stat-label">启用中</span>
      <b class="stat-value">{{ stats.enabled }}</b>
      <span class="stat-meta">参与检查与画像</span>
    </div>
    <div class="stat">
      <span class="stat-label">已配密码</span>
      <b class="stat-value">{{ stats.withPassword }}</b>
      <span class="stat-meta muted">AES-GCM 加密存储</span>
    </div>
    <div class="stat">
      <span class="stat-label">当前筛选</span>
      <b class="stat-value">{{ datasources.length }}</b>
      <span class="stat-meta muted">共 {{ allDatasources.length }}</span>
    </div>
  </div>

  <!-- 表单：作为抽屉出现在列表上方，而不是弹窗。弹窗会遮住列表，
       而配置数据源时经常要对照现有配置 -->
  <section v-if="showForm" class="form">
    <h2 class="form__title">{{ editing == null ? '新增数据源' : `编辑数据源 #${editing}` }}</h2>

    <div class="form__grid">
      <label class="field">
        <span class="field__label">名称</span>
        <input v-model="form.name" class="input" placeholder="如：订单库-生产" />
      </label>

      <label class="field">
        <span class="field__label">类型</span>
        <select v-model="form.dbType" class="input" @change="onDbTypeChange">
          <option v-for="t in DB_TYPES" :key="t.value" :value="t.value">{{ t.label }}</option>
        </select>
      </label>

      <label class="field field--wide">
        <span class="field__label">JDBC URL</span>
        <input
          v-model="form.url"
          class="input mono"
          :placeholder="form.dbType === 'ELASTICSEARCH'
            ? 'http://es-host:9200'
            : 'jdbc:mysql://127.0.0.1:13307/orders?useSSL=false'"
        />
        <span v-if="form.dbType === 'ELASTICSEARCH'" class="field-note">
          ES 走 x-pack SQL 插件的 HTTP 接口，不是 JDBC。
          填集群地址即可（如 http://es-host:9200）。
        </span>
      </label>

      <label v-if="form.dbType !== 'ELASTICSEARCH'" class="field">
        <span class="field__label">驱动类</span>
        <input v-model="form.driverClass" class="input mono" />
      </label>

      <label class="field">
        <span class="field__label">用户名</span>
        <input v-model="form.username" class="input mono" autocomplete="off" />
      </label>

      <label class="field">
        <span class="field__label">
          密码
          <span v-if="editing != null" class="field__hint">留空表示不修改</span>
        </span>
        <input
          v-model="form.password"
          class="input mono"
          type="password"
          autocomplete="new-password"
          :placeholder="editing == null ? '必填；无密码请留空串' : '不修改则留空'"
        />
      </label>

      <label class="field field--inline">
        <input v-model="form.enabled" type="checkbox" />
        <span class="field__label">启用</span>
      </label>
    </div>

    <div v-if="testResult" class="test" :class="testResult.ok ? 'test--ok' : 'test--bad'">
      {{ testResult.ok ? '✓' : '✗' }} {{ testResult.message }}
      <span class="test__ms num">{{ testResult.durationMs }}ms</span>
    </div>

    <div class="form__actions">
      <button class="act" :disabled="busy" @click="test">测试连接</button>
      <span class="form__spacer" />
      <button class="act" :disabled="busy" @click="showForm = false">取消</button>
      <button class="act act-primary" :disabled="busy" @click="save">保存</button>
    </div>
  </section>

  <AsyncBlock :loading="loading" :error="error" @retry="load">
    <section v-if="datasources.length > 0" class="table-card">
      <div class="toolbar">
        <label class="toolbar-search">
          <svg viewBox="0 0 16 16" aria-hidden="true">
            <circle cx="7" cy="7" r="4.5" fill="none" stroke="currentColor" stroke-width="1.5" />
            <path d="m10.5 10.5 3 3" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" />
          </svg>
          <input
            v-model="query"
            type="search"
            placeholder="搜索名称、类型、连接串或用户名…"
            aria-label="搜索数据源"
          />
          <button
            v-if="query"
            type="button"
            class="toolbar-search__clear"
            aria-label="清空搜索"
            @click="query = ''"
          >×</button>
        </label>
        <span class="count">
          {{ query && datasources.length !== allDatasources.length
            ? `${datasources.length} / ${allDatasources.length}` : allDatasources.length }} 个
        </span>
      </div>

      <DataTable>
      <template #head>
        <tr>
          <th style="width: 150px">名称</th>
          <th style="width: 100px">类型</th>
          <th>连接</th>
          <th style="width: 88px">密码</th>
          <th style="width: 62px">启用</th>
          <th style="width: 146px" class="right">操作</th>
        </tr>
      </template>
      <template #body>
        <tr v-for="d in pagedDatasources" :key="d.id">
          <td class="name">{{ d.name }}</td>
          <td><code>{{ d.dbType }}</code></td>
          <td class="conn">
            <span class="conn__url num">{{ d.url }}</span>
            <span class="conn__user num">{{ d.username ?? '（无）' }}</span>
          </td>
          <td>
            <span class="state" :class="d.hasPassword ? 'state-on' : 'state-off'">
              {{ d.hasPassword ? '已配置' : '未配置' }}
            </span>
          </td>
          <td class="tiny">{{ d.enabled ? '是' : '否' }}</td>
          <td>
            <div class="row-actions">
              <button class="act" type="button" @click="openEdit(d)">编辑</button>
              <button class="act act-danger" type="button" @click="remove(d)">删除</button>
            </div>
          </td>
        </tr>
      </template>
      </DataTable>

      <!--
        分页放在卡片底部、表格之下。
        与检查页的表清单同一做法：超过一页才出现，且带细上边线
        让它看起来是表格的附属，而不是一个独立控件。
      -->
      <div v-if="datasources.length > PAGE_SIZE" class="card-foot">
        <Pagination
          :page="page"
          :size="PAGE_SIZE"
          :total="datasources.length"
          :disabled="loading"
          @update:page="(p) => (page = p)"
        />
      </div>
    </section>

    <div v-else-if="!loading && allDatasources.length > 0" class="empty">
      <p class="empty__title">没有匹配「{{ query }}」的数据源</p>
      <p class="empty__hint">
        <button type="button" class="empty__link" @click="query = ''">清空搜索</button>
        可以看到全部 {{ allDatasources.length }} 个。
      </p>
    </div>

    <div v-else-if="!loading" class="empty">
      <p class="empty__title">还没有数据源</p>
      <p class="empty__hint">
        先添加一个被监控的数据库，才能接入表与配置检查。
      </p>
      <button class="act act-primary" type="button" @click="openCreate">
        新增数据源
      </button>
    </div>
  </AsyncBlock>
</template>

<style scoped>
/* ── 页头 ── */
.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-4);
  margin-bottom: var(--space-5);
}

.page-head__text {
  min-width: 0;
}

.page-title {
  font-family: var(--font-display);
  font-size: var(--text-2xl);
  font-weight: 750;
  letter-spacing: -0.02em;
  line-height: 1.2;
}

.sub {
  max-width: 68ch;
  margin-top: var(--space-2);
  font-size: var(--text-sm);
  line-height: 1.65;
  color: var(--ink-soft);
}

.page-head__actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 2px;
  flex: none;
}

/* ── 动作按钮：iam-platform 表格操作列的 .act 语汇 ── */
.act {
  display: inline-flex;
  align-items: center;
  padding: 6px 11px;
  border: none;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--ink-soft);
  font-size: var(--text-sm);
  font-family: inherit;
  font-weight: 550;
  white-space: nowrap;
  text-decoration: none;
  cursor: pointer;
  transition:
    background-color var(--duration-fast) var(--ease-out),
    color var(--duration-fast) var(--ease-out),
    opacity var(--duration-fast) var(--ease-out);
}

.act:hover:not(:disabled) {
  background: var(--accent-soft);
  color: var(--ink);
}

.act:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.act-primary {
  background: var(--ink);
  color: var(--paper);
}

.act-primary:hover:not(:disabled) {
  background: var(--ink);
  color: var(--paper);
  opacity: 0.86;
}

.act-danger {
  color: var(--ink-soft);
}

.act-danger:hover:not(:disabled) {
  background: var(--danger-soft);
  color: var(--danger-ink);
}

/* 表格里的操作按钮更小：一列里的小操作，不是页头的主操作 */
td .act {
  padding: 4px 7px;
  font-size: 0.75rem;
}

/* ── 概览四格 ── */
.stats {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
  margin-bottom: var(--space-5);
}

@media (max-width: 780px) {
  .stats {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

.stat {
  display: flex;
  flex-direction: column;
  gap: 5px;
  /* grid 子项默认 min-width:auto，内容过宽会撑开轨道，四格就不再等宽 */
  min-width: 0;
  padding: 16px 18px;
  background: var(--surface);
  border-radius: var(--radius);
  box-shadow: var(--shadow-sm);
}

.stat-label {
  font-size: 0.6875rem;
  color: var(--ink-soft);
}

.stat-value {
  font-family: var(--font-mono);
  font-size: 1.5rem;
  font-weight: 700;
  line-height: 1;
  letter-spacing: -0.02em;
  font-variant-numeric: tabular-nums;
}

.stat-meta {
  font-size: 0.625rem;
  color: var(--ink-faint);
}

.stat-meta.muted {
  color: var(--ink-faint);
}

/* ── 表格卡 ── */
.table-card {
  background: var(--surface);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-sm);
  overflow: hidden;
}

.toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 7px;
  padding: 13px 16px;
  border-bottom: 1px solid var(--line);
}

.form__spacer {
  flex: 1;
}

.toolbar-search {
  display: flex;
  align-items: center;
  gap: 6px;
  width: 280px;
  height: 32px;
  padding: 0 9px;
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface-sunk);
  transition: box-shadow var(--duration-fast) var(--ease-out);
}

.toolbar-search:focus-within {
  box-shadow: var(--focus-ring);
}

.toolbar-search svg {
  flex: none;
  width: 13px;
  height: 13px;
  color: var(--ink-faint);
}

.toolbar-search input {
  flex: 1;
  min-width: 0;
  border: none;
  background: transparent;
  color: var(--ink);
  font-size: var(--text-xs);
  font-family: inherit;
  outline: none;
}

.toolbar-search input::-webkit-search-cancel-button {
  display: none;
}

.toolbar-search__clear {
  flex: none;
  width: 17px;
  height: 17px;
  padding: 0;
  border: none;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--ink-faint);
  font-size: 13px;
  line-height: 1;
  cursor: pointer;
}

.toolbar-search__clear:hover {
  color: var(--ink);
}

.count {
  margin-left: auto;
  font-size: var(--text-xs);
  color: var(--ink-faint);
  font-variant-numeric: tabular-nums;
}

/* 分页区：细上边线让它与表格分开，但不抢视线 */
.card-foot {
  padding: var(--space-2) var(--space-4) var(--space-3);
  border-top: 1px solid var(--line);
}

.empty__link {
  padding: 0;
  border: none;
  background: none;
  color: var(--ink);
  text-decoration: underline;
  text-underline-offset: 2px;
  cursor: pointer;
  font-size: inherit;
}

@media (max-width: 720px) {
  .page-head {
    flex-direction: column;
  }

  .page-head__actions {
    width: 100%;
  }

  .form__spacer {
  flex: 1;
}

.toolbar-search {
    width: 100%;
  }
}

.notice {
  padding: var(--space-2) var(--space-3);
  margin-bottom: var(--space-3);
  background: var(--accent-soft);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  font-size: var(--text-sm);
}

.form {
  border: 1px solid var(--line-strong);
  border-radius: var(--radius-lg);
  background: var(--surface);
  padding: var(--space-4);
  margin-bottom: var(--space-4);
}

.form__title {
  font-size: var(--text-base);
  margin-bottom: var(--space-3);
}

.form__grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-3);
}

@media (max-width: 720px) {
  .form__grid {
    grid-template-columns: 1fr;
  }
}

.field {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
}

.field--wide {
  grid-column: 1 / -1;
}

.field--inline {
  flex-direction: row;
  align-items: center;
  gap: var(--space-2);
}

.field__label {
  font-size: var(--text-xs);
  color: var(--ink-faint);
  letter-spacing: 0.02em;
}

.field__hint {
  color: var(--ink-faint);
  font-style: italic;
}

.input {
  border: 1px solid var(--line-strong);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--ink);
  padding: 5px 8px;
  font: inherit;
  font-size: var(--text-sm);
  width: 100%;
}

.input:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: -1px;
}

.mono {
  font-family: var(--font-mono);
}

.test {
  margin-top: var(--space-3);
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-sm);
  font-size: var(--text-sm);
  display: flex;
  gap: var(--space-3);
  align-items: baseline;
}

.test--ok {
  background: var(--pass-soft);
  border: 1px solid var(--line-strong);
  color: var(--pass);
}

.test--bad {
  background: var(--fail-soft);
  border: 1px solid var(--line-strong);
  color: var(--fail);
}

.test__ms {
  font-size: var(--text-xs);
  opacity: 0.8;
}

.form__actions {
  margin-top: var(--space-4);
  display: flex;
  gap: var(--space-2);
}

.name {
  font-weight: 550;
}

.conn {
  display: flex;
  flex-direction: column;
  gap: 0;
  min-width: 0;
}

.conn__url {
  font-size: var(--text-xs);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.conn__user {
  font-size: var(--text-xs);
  color: var(--ink-faint);
}

.ok { color: var(--pass); }

.row-actions {
  display: flex;
  justify-content: flex-end;
  gap: var(--space-2);
}







.empty {
  padding: var(--space-7) var(--space-5);
  border: 1px dashed var(--line-strong);
  border-radius: var(--radius-lg);
  text-align: center;
  background: var(--surface);
}

.empty__title { font-weight: 650; margin-bottom: var(--space-2); }

.empty__hint {
  font-size: var(--text-sm);
  color: var(--ink-faint);
  max-width: 46ch;
  margin: 0 auto;
  line-height: 1.65;
}
</style>
