<script setup lang="ts">
/**
 * 工具结构化描述的四段输入 + 拼装预览。
 *
 * 两种形态由 compact 控制：
 * - 默认（false）：内部用 el-form-item 渲染，供包在 el-form 里的编辑页使用；
 * - compact（true）：用紧凑 div 布局，供无 el-form 上下文的导入向导展开行使用。
 *
 * 预览逻辑刻意与后端 ToolDescriptionService#compose 保持同规则，
 * 但**不参与提交**——提交只发四段结构，成品文本由后端拼装，避免两套实现漂移。
 */
import { computed } from 'vue'
import type { ToolDescriptionParts } from '@/types'
import { composeDescription } from '@/utils/tool-description'

const props = withDefaults(defineProps<{ modelValue?: ToolDescriptionParts; compact?: boolean }>(), {
  compact: false
})

const emit = defineEmits<{ 'update:modelValue': [ToolDescriptionParts] }>()

interface FieldDef {
  key: 'audience' | 'whenToUse' | 'returns' | 'cautions'
  label: string
  required?: boolean
  maxlength: number
  placeholder: string
  hint?: string
}

const FIELDS: FieldDef[] = [
  {
    key: 'audience',
    label: '做什么',
    required: true,
    maxlength: 100,
    placeholder: '查询订单详情',
    hint: '一句话说明用途，不要写接口文档；模型靠这句决定是否调用'
  },
  {
    key: 'whenToUse',
    label: '何时用',
    maxlength: 200,
    placeholder: '用户提供了订单号，或需要列出某用户的订单',
    hint: '不用自己写「当…时使用」，系统会自动补全，写了也不会重复'
  },
  {
    key: 'returns',
    label: '返回什么',
    maxlength: 200,
    placeholder: '订单列表，含状态与金额'
  },
  {
    key: 'cautions',
    label: '注意事项',
    maxlength: 200,
    placeholder: '需要订单查询权限；单次最多 100 条'
  }
]

function valueOf(key: FieldDef['key']): string {
  return props.modelValue?.[key] ?? ''
}

function patch(key: FieldDef['key'], value: string) {
  emit('update:modelValue', { ...(props.modelValue ?? {}), [key]: value })
}

const composed = computed(() => composeDescription(props.modelValue))
</script>

<template>
  <div class="tdf" :class="{ compact }">
    <template v-if="!compact">
      <el-form-item v-for="f in FIELDS" :key="f.key" :label="f.label" :required="f.required">
        <el-input
          :model-value="valueOf(f.key)"
          :maxlength="f.maxlength"
          show-word-limit
          :placeholder="f.placeholder"
          @update:model-value="(v: string) => patch(f.key, v)"
        />
        <p v-if="f.hint" class="form-tip">{{ f.hint }}</p>
      </el-form-item>
      <el-form-item label="最终描述">
        <div class="desc-preview" :class="{ empty: !composed }">
          {{ composed || '填写「做什么」后自动生成' }}
        </div>
      </el-form-item>
    </template>

    <template v-else>
      <div v-for="f in FIELDS" :key="f.key" class="mini-field">
        <label>
          {{ f.label }}<i v-if="f.required" class="req">*</i>
          <span class="cnt">{{ valueOf(f.key).length }}/{{ f.maxlength }}</span>
        </label>
        <input
          class="inp"
          :value="valueOf(f.key)"
          :maxlength="f.maxlength"
          :placeholder="f.placeholder"
          @input="patch(f.key, ($event.target as HTMLInputElement).value)"
        />
        <p v-if="f.hint" class="hint">{{ f.hint }}</p>
      </div>
      <div class="mini-field">
        <label>最终描述</label>
        <div class="desc-preview" :class="{ empty: !composed }">
          {{ composed || '填写「做什么」后自动生成' }}
        </div>
      </div>
    </template>
  </div>
</template>

<style scoped>
.desc-preview {
  width: 100%;
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-sm);
  background: var(--c-bg-subtle, rgba(255, 255, 255, 0.04));
  color: var(--c-text);
  font-size: 13px;
  line-height: 1.6;
}
.desc-preview.empty {
  color: var(--c-muted);
}
.tdf.compact {
  display: grid;
  gap: var(--space-3);
}
.mini-field label {
  display: flex;
  align-items: baseline;
  gap: 2px;
  margin-bottom: 4px;
  font-size: var(--fs-xs);
  color: var(--c-muted);
}
.mini-field .req {
  color: var(--c-danger, #f56c6c);
  font-style: normal;
}
.mini-field .cnt {
  margin-left: auto;
  font-size: 11px;
  color: var(--c-muted);
}
.mini-field .hint {
  margin: 4px 0 0;
  font-size: var(--fs-xs);
  color: var(--c-muted);
}
</style>
