import type { SourcePreference } from './engine'

/** The host exposes TEXT but not Android's password input flag. Inspect metadata, never the value. */
export function isSensitivePreference(row: SourcePreference): boolean {
  if (row.type !== 'TEXT' && row.type !== 'UNKNOWN' && row.type !== 'PASSWORD') return false
  const name = `${row.key ?? ''} ${row.title ?? ''}`.normalize('NFKC').toLowerCase().replace(/[\s_.-]+/g, '')
  return row.type === 'PASSWORD' || /password|passwd|passphrase|passcode|pwd|apikey|accesskey|authkey|privatekey|credential|secret|token|authorization|bearer|cookie|密码|密碼|口令|密钥|密鑰|金鑰|令牌|凭证|憑證|パスワード/.test(name)
}

/** Shared by the read-only preview and the editable preference screen/readback. */
export function preferenceText(row: SourcePreference): string {
  if (isSensitivePreference(row)) return row.value ? '已设置（已隐藏）' : '未设置'
  switch (row.type) {
    case 'BOOLEAN':
      return row.value === 'true' ? '开（true）' : row.value === 'false' ? '关（false）' : '（未设置）'
    case 'LIST': {
      const selected = row.entries.find((entry) => entry.value === row.value)
      return selected ? `${selected.label}（${selected.value}）` : row.value ?? '（未设置）'
    }
    case 'MULTI_SELECT':
      return row.values.length > 0 ? row.values.join('、') : '（空）'
    case 'TEXT':
      return row.value?.trim() ? row.value : '（空）'
    default:
      return row.value ?? '—'
  }
}
