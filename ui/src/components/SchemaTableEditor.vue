<script setup lang="ts">
/**
 * 入参 Schema 行式表格编辑器（§3.2）
 * 行模型 ⇄ JSON Schema 双向同步；支持从 JSON Schema 导入（Monaco 弹层）。
 */
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { Delete, Plus, Upload } from '@/components/icons'
import type { JsonSchema, JsonSchemaType, SchemaRow } from '@/types'
import MonacoEditor from './MonacoEditor.vue'

const props = defineProps<{ modelValue?: JsonSchema }>()
const emit = defineEmits<{ 'update:modelValue': [JsonSchema] }>()

const rows = ref<SchemaRow[]>(schemaToRows(props.modelValue))
const TYPE_OPTIONS: JsonSchemaType[] = ['string', 'number', 'integer', 'boolean', 'object', 'array']

/* ---- 行模型 → JSON Schema ---- */
function rowsToSchema(list: SchemaRow[]): JsonSchema {
  const properties: Record<string, JsonSchema> = {}
  const required: string[] = []
  for (const r of list) {
    if (!r.name) continue
    const prop: JsonSchema = {
      type: r.type,
      ...(r.description ? { description: r.description } : {})
    }
    // 示例值不是合法 JSON 且非 string 类型时丢弃，避免产出类型错误的 Schema
    const example = r.example ? coerceExample(r.example, r.type) : undefined
    if (example !== undefined) prop.example = example
    properties[r.name] = prop
    if (r.required) required.push(r.name)
  }
  return { type: 'object', properties, ...(required.length ? { required } : {}) }
}

/* ---- JSON Schema → 行模型（一期一层平铺，嵌套 object 保留为整体） ---- */
function schemaToRows(schema?: JsonSchema): SchemaRow[] {
  const propsMap = schema?.properties ?? {}
  const required = new Set(schema?.required ?? [])
  return Object.entries(propsMap).map(([name, s]) => ({
    name,
    type: (s?.type as JsonSchemaType) || 'string',
    required: required.has(name),
    description: (s?.description as string) || '',
    example: s?.example !== undefined ? JSON.stringify(s.example) : ''
  }))
}

function coerceExample(raw: string, type: JsonSchemaType): unknown {
  try {
    return JSON.parse(raw)
  } catch {
    return type === 'string' ? raw : undefined
  }
}

watch(rows, () => emit('update:modelValue', rowsToSchema(rows.value)), { deep: true })

// 父级程序化改写 schema（如 AI 补全描述）后回显到行；内容一致就不动，避免与上面的 emit 形成回环
watch(
  () => props.modelValue,
  (v) => {
    const next = schemaToRows(v)
    if (JSON.stringify(next) === JSON.stringify(rows.value)) return
    rows.value = next
  },
  { deep: true }
)

function addRow() {
  rows.value.push({ name: '', type: 'string', required: false, description: '', example: '' })
}
function removeRow(idx: number) {
  rows.value.splice(idx, 1)
}

/* ---- JSON Schema 导入（双向同步） ---- */
const importVisible = ref(false)
const importText = ref('')
function openImport() {
  importText.value = JSON.stringify(rowsToSchema(rows.value), null, 2)
  importVisible.value = true
}
function applyImport() {
  try {
    const parsed = JSON.parse(importText.value) as JsonSchema
    if (parsed.type !== 'object' || !parsed.properties) {
      ElMessage.error('仅支持 object 类型的 JSON Schema（含 properties）')
      return
    }
    rows.value = schemaToRows(parsed)
    importVisible.value = false
    ElMessage.success('已从 JSON Schema 同步')
  } catch {
    ElMessage.error('JSON 解析失败，请检查格式')
  }
}

const jsonPreview = computed(() => JSON.stringify(rowsToSchema(rows.value), null, 2))
defineExpose({ rows })
</script>

<template>
  <div class="schema-editor">
    <div class="schema-toolbar">
      <span class="text-tertiary text-sm">入参 Schema</span>
      <el-button text size="small" :icon="Upload" @click="openImport">JSON 同步</el-button>
    </div>
    <el-table :data="rows" size="default" class="schema-table">
      <el-table-column label="参数名" min-width="160">
        <template #default="{ row }">
          <el-input v-model="row.name" placeholder="orderId" size="small" />
        </template>
      </el-table-column>
      <el-table-column label="类型" width="130">
        <template #default="{ row }">
          <el-select v-model="row.type" size="small">
            <el-option v-for="t in TYPE_OPTIONS" :key="t" :label="t" :value="t" />
          </el-select>
        </template>
      </el-table-column>
      <el-table-column label="必填" width="70" align="center">
        <template #default="{ row }">
          <el-checkbox v-model="row.required" />
        </template>
      </el-table-column>
      <el-table-column label="描述" min-width="180">
        <template #default="{ row }">
          <el-input v-model="row.description" placeholder="订单号" size="small" />
        </template>
      </el-table-column>
      <el-table-column label="示例" min-width="120">
        <template #default="{ row }">
          <el-input v-model="row.example" placeholder='"SO202609210001"' size="small" />
        </template>
      </el-table-column>
      <el-table-column label="" width="56" align="center">
        <template #default="{ $index }">
          <el-button text size="small" class="btn-danger-calm" :icon="Delete" @click="removeRow($index)" />
        </template>
      </el-table-column>
      <template #empty>
        <span class="text-tertiary text-sm">还没有参数，点击下方按钮添加</span>
      </template>
    </el-table>
    <el-button text size="small" :icon="Plus" class="add-btn" @click="addRow">添加参数</el-button>

    <el-dialog v-model="importVisible" title="JSON Schema 同步" width="640px">
      <p class="dialog-tip">编辑下方 JSON Schema，确认后同步为行式表格（嵌套 object 将保留为整体入参）。</p>
      <MonacoEditor v-model="importText" language="json" height="320px" />
      <template #footer>
        <el-button @click="importVisible = false">取消</el-button>
        <el-button type="primary" @click="applyImport">同步到表格</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.schema-toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: var(--space-2);
}
.text-sm {
  font-size: var(--text-sm);
}
.schema-table {
  width: 100%;
}
.add-btn {
  margin-top: var(--space-2);
}
.dialog-tip {
  margin: 0 0 var(--space-3);
  color: var(--text-secondary);
  font-size: var(--text-sm);
}
</style>
