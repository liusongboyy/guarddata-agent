<script setup lang="ts">
/**
 * 数据源管理。
 *
 * ## 密码只进不出
 *
 * 列表里没有密码字段（后端 DTO 里就没有），只有「已配置」。
 * 编辑时密码留空 = 不改，与后端的三态语义对齐。
 */
import { onMounted, reactive, ref } from 'vue'
import {
  createDatasource,
  deleteDatasource,
  listDatasources,
  testConnection,
  updateDatasource,
} from '../api/guard'
import { errorMessage } from '../api/http'
import type { ConnectionTestResult, Datasource, DatasourceSaveRequest } from '../api/types'
import AsyncBlock from '../components/AsyncBlock.vue'
import DataTable from '../components/DataTable.vue'
import PageHeader from '../components/PageHeader.vue'

const datasources = ref<Datasource[]>([])
const loading = ref(true)
const error = ref<unknown>(null)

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
]

async function load() {
  loading.value = true
  error.value = null
  try {
    datasources.value = await listDatasources()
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

async function remove(d: Datasource) {
  if (!window.confirm(`删除数据源「${d.name}」？`)) return
  busy.value = true
  notice.value = ''
  try {
    await deleteDatasource(d.id)
    await load()
  } catch (e) {
    notice.value = errorMessage(e)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <PageHeader
    title="数据源"
    description="被监控的数据库。密码使用 AES-GCM 加密存储，保存后连密文都不回显。"
  >
    <template #actions>
      <button class="btn" @click="openCreate">新增数据源</button>
    </template>
  </PageHeader>

  <p v-if="notice" class="notice">{{ notice }}</p>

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
          placeholder="jdbc:mysql://127.0.0.1:13307/orders?useSSL=false"
        />
      </label>

      <label class="field">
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
      <button class="btn" :disabled="busy" @click="test">测试连接</button>
      <button class="btn btn--primary" :disabled="busy" @click="save">保存</button>
      <button class="btn btn--quiet" :disabled="busy" @click="showForm = false">取消</button>
    </div>
  </section>

  <AsyncBlock :loading="loading" :error="error" @retry="load">
    <DataTable v-if="datasources.length > 0">
      <template #head>
        <tr>
          <th style="width: 150px">名称</th>
          <th style="width: 100px">类型</th>
          <th>连接</th>
          <th style="width: 74px">密码</th>
          <th style="width: 66px">启用</th>
          <th style="width: 130px" />
        </tr>
      </template>
      <template #body>
        <tr v-for="d in datasources" :key="d.id">
          <td class="name">{{ d.name }}</td>
          <td><code>{{ d.dbType }}</code></td>
          <td class="conn">
            <span class="conn__url num">{{ d.url }}</span>
            <span class="conn__user num">{{ d.username ?? '（无）' }}</span>
          </td>
          <td>
            <span :class="d.hasPassword ? 'ok' : 'faint'" class="tiny">
              {{ d.hasPassword ? '已配置' : '未配置' }}
            </span>
          </td>
          <td class="tiny">{{ d.enabled ? '是' : '否' }}</td>
          <td class="actions">
            <button class="link" @click="openEdit(d)">编辑</button>
            <button class="link link--danger" @click="remove(d)">删除</button>
          </td>
        </tr>
      </template>
    </DataTable>

    <div v-else class="empty">
      <p class="empty__title">还没有数据源</p>
      <p class="empty__hint">
        先添加一个被监控的数据库，才能接入表与配置检查。
      </p>
    </div>
  </AsyncBlock>
</template>

<style scoped>
.notice {
  padding: var(--sp-2) var(--sp-3);
  margin-bottom: var(--sp-3);
  background: var(--accent-soft);
  border: 1px solid var(--line);
  border-radius: 2px;
  font-size: var(--text-sm);
}

.form {
  border: 1px solid var(--line-strong);
  border-radius: var(--radius-lg);
  background: var(--surface);
  padding: var(--sp-4);
  margin-bottom: var(--sp-4);
}

.form__title {
  font-size: var(--text-md);
  margin-bottom: var(--sp-3);
}

.form__grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--sp-3);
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
  gap: var(--sp-2);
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
  border-radius: 2px;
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
  margin-top: var(--sp-3);
  padding: var(--sp-2) var(--sp-3);
  border-radius: 2px;
  font-size: var(--text-sm);
  display: flex;
  gap: var(--sp-3);
  align-items: baseline;
}

.test--ok {
  background: var(--pass-soft);
  border: 1px solid var(--pass-line);
  color: var(--pass);
}

.test--bad {
  background: var(--fail-soft);
  border: 1px solid var(--fail-line);
  color: var(--fail);
}

.test__ms {
  font-size: var(--text-xs);
  opacity: 0.8;
}

.form__actions {
  margin-top: var(--sp-4);
  display: flex;
  gap: var(--sp-2);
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

.actions {
  display: flex;
  gap: var(--sp-3);
}

.link {
  border: none;
  background: none;
  padding: 0;
  color: var(--accent);
  font-size: var(--text-sm);
}

.link:hover { text-decoration: underline; }

.link--danger { color: var(--fail); }

.btn {
  border: 1px solid var(--line-strong);
  background: var(--surface);
  color: var(--ink);
  padding: 3px 12px;
  border-radius: 2px;
  font-size: var(--text-sm);
}

.btn:hover:not(:disabled) { background: var(--surface-sunk); }

.btn:disabled { opacity: 0.5; cursor: not-allowed; }

.btn--primary {
  background: var(--ink);
  border-color: var(--ink);
  color: var(--paper);
  font-weight: 550;
}

.btn--primary:hover:not(:disabled) { background: var(--ink-soft); }

.btn--quiet { color: var(--ink-soft); }

.empty {
  padding: var(--sp-7) var(--sp-5);
  border: 1px dashed var(--line-strong);
  border-radius: var(--radius-lg);
  text-align: center;
}

.empty__title { font-weight: 550; margin-bottom: var(--sp-1); }

.empty__hint {
  font-size: var(--text-sm);
  color: var(--ink-faint);
  max-width: 46ch;
  margin: 0 auto;
}
</style>
