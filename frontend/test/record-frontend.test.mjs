import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { runInNewContext } from 'node:vm'
import { parseOptionalPrice } from '../src/utils/price.mjs'
import { createOperationId } from '../src/utils/operation-id.mjs'

const source = async (path) => readFile(new URL(path, import.meta.url), 'utf8')

test('品茶记录接口覆盖新增、分页、详情、修改和删除', async () => {
  const api = await source('../src/api/records.js')

  assert.match(api, /url: '\/api\/records'/)
  assert.match(api, /url: `\/api\/records\/\$\{id\}`/)
  assert.match(api, /method: 'POST'/)
  assert.match(api, /method: 'PUT'/)
  assert.match(api, /method: 'DELETE'/)
})

test('茶记列表为游客提供登录引导，并支持刷新、分页和删除确认', async () => {
  const page = await source('../src/pages/record/list.vue')

  assert.match(page, /v-if="!isLoggedIn"/)
  assert.match(page, /登录后，记录每一盏茶的味道与心情/)
  assert.match(page, /onPullDownRefresh/)
  assert.match(page, /onReachBottom/)
  assert.match(page, /listRecords\(1, PAGE_SIZE\)/)
  assert.match(page, /uni\.showModal/)
  assert.match(page, /deleteRecord\(id\)/)
})

test('品茶记录编辑页包含固定选项、数字转换和新增修改提交', async () => {
  const page = await source('../src/pages/record/edit.vue')

  assert.match(page, /const categoryOptions = \['绿茶', '白茶', '黄茶', '青茶', '红茶', '黑茶', '花草'\]/)
  assert.match(page, /const acquisitionOptions = \['线上购买', '线下购买', '朋友赠送', '其他'\]/)
  assert.match(page, /function optionalNumber\(value\)/)
  assert.match(page, /createRecord\(payload\)/)
  assert.match(page, /updateRecord\(recordId\.value, payload\)/)
  assert.doesNotMatch(page, /\bbrewTime\b/)
})

test('品茶记录编辑页支持选择、上传、预览和删除照片', async () => {
  const page = await source('../src/pages/record/edit.vue')
  const api = await source('../src/api/records.js')

  assert.match(api, /export function uploadRecordImage/)
  assert.match(page, /uni\.chooseImage/)
  assert.match(page, /uploadRecordImage\(filePath\)/)
  assert.match(page, /uni\.previewImage/)
  assert.match(page, /removeImage\(index\)/)
  assert.match(page, /最多 9 张/)
  assert.match(page, /:disabled="loadingDetail \|\| saving \|\| uploading \|\| submitted"/)
})

test('可选价格保留未填写，区分空白与 0', () => {
  for (const raw of [null, undefined, '', '   ', '\t\n']) {
    assert.deepEqual(parseOptionalPrice(raw), { ok: true, value: null })
  }
  for (const raw of [0, '0', '0.00', ' 000.00 ']) {
    assert.deepEqual(parseOptionalPrice(raw), { ok: true, value: 0 })
  }
})

test('可选价格接受最多 8 位整数和 2 位小数', () => {
  for (const raw of [12.5, '12.5', '12.50', ' 12.50 ']) {
    assert.deepEqual(parseOptionalPrice(raw), { ok: true, value: 12.5 })
  }
  assert.deepEqual(parseOptionalPrice('99999999.99'), { ok: true, value: 99999999.99 })
})

test('可选价格拒绝负数并提示不能小于 0', () => {
  for (const raw of [-1, '-1', '-0.01', '-99999999.99']) {
    assert.deepEqual(parseOptionalPrice(raw), { ok: false, message: '价格不能小于 0' })
  }
})

test('可选价格拒绝超过两位小数，绝不四舍五入', () => {
  for (const raw of [12.345, '12.345', '0.001', '12.500']) {
    assert.deepEqual(parseOptionalPrice(raw), {
      ok: false,
      message: '请输入有效的价格，最多 8 位整数、2 位小数'
    })
  }
})

test('可选价格拒绝超过 8 位的整数部分', () => {
  for (const raw of [100000000, '100000000', '100000000.00', '999999999.99']) {
    assert.deepEqual(parseOptionalPrice(raw), { ok: false, message: '价格最多 8 位整数' })
  }
})

test('可选价格拒绝 Number 能接受但不符合价格语义的文本和非有限数', () => {
  for (const raw of [
    'abc', '1e3', '1E3', '+1', '12,5', '12,500.00', '.5', '12.',
    '12.3.4', '1 2', '0x10', 'NaN', 'Infinity', NaN, Infinity, -Infinity
  ]) {
    assert.deepEqual(parseOptionalPrice(raw), {
      ok: false,
      message: '请输入有效的价格，最多 8 位整数、2 位小数'
    })
  }
})

test('品茶记录新增和修改共用严格价格解析，price 不再经过 optionalNumber', async () => {
  const page = await source('../src/pages/record/edit.vue')

  assert.match(page, /import \{ parseOptionalPrice \} from '@\/utils\/price\.mjs'/)
  assert.match(page, /function optionalNumber\(value\)/)
  assert.match(page, /brewTemp: optionalNumber\(form\.brewTemp\)/)
  assert.match(page, /price: record\.price \?\? ''/)
  assert.doesNotMatch(page, /optionalNumber\(form\.price\)/)
  assert.doesNotMatch(page, /price\s*:\s*optionalNumber\(/)

  const validate = page.match(/(?:^|\n)function validate\(\) \{[\s\S]*?\n\}/)?.[0] ?? ''
  assert.notEqual(validate, '')
  assert.match(validate, /const priceResult = parseOptionalPrice\(form\.price\)/)
  assert.match(validate, /if \(!priceResult\.ok\) \{[\s\S]*?title: priceResult\.message[\s\S]*?return false/)
  assert.match(validate, /const payload = buildPayload\(priceResult\.value\)/)
  assert.ok(validate.indexOf('parseOptionalPrice(form.price)') < validate.indexOf('if (!payload.teaName'))
  assert.doesNotMatch(validate, /payload\.price < 0/)

  const submit = page.match(/(?:^|\n)async function submit\(\) \{[\s\S]*?\n\}/)?.[0] ?? ''
  assert.notEqual(submit, '')
  assert.match(submit, /if \(saving\.value \|\| uploading\.value \|\| submitted\.value \|\| loadingDetail\.value \|\| !validate\(\)\) return/)
  assert.match(submit, /const priceResult = parseOptionalPrice\(form\.price\)/)
  assert.match(submit, /if \(!priceResult\.ok\) return/)
  assert.match(submit, /const payload = buildPayload\(priceResult\.value\)/)
  assert.ok(submit.indexOf('parseOptionalPrice(form.price)') < submit.indexOf('buildPayload(priceResult.value)'))
  assert.ok(submit.indexOf('buildPayload(priceResult.value)') < submit.indexOf('updateRecord(recordId.value, payload)'))
  assert.ok(submit.indexOf('buildPayload(priceResult.value)') < submit.indexOf('createRecord(payload)'))
})

test('价格输入保留原文，新增和编辑都阻止保存未完成的小数', async () => {
  const page = await source('../src/pages/record/edit.vue')
  const priceInput = page.match(/<input\b[^>]*v-model="form\.price"[^>]*>/)?.[0]
  assert.ok(priceInput)
  assert.equal(priceInput.match(/\btype="([^"]+)"/)?.[1], 'text')
  assert.equal(priceInput.match(/\binputmode="([^"]+)"/)?.[1], 'decimal')
  assert.match(priceInput, /:maxlength="-1"/)

  const calls = []
  const toasts = []
  const script = page.split('<script setup>')[1].split('</script>')[0].replace(/^import .*$/gm, '')
  const { form, recordId, submit } = runInNewContext(script + '\n;({ form, recordId, submit })', {
    ref: value => ({ value }),
    reactive: value => value,
    computed: get => ({ get value() { return get() } }),
    useUserStore: () => ({ isLoggedIn: true }),
    authSessionVersion: { value: 0 }, watch() {}, onUnmounted() {},
    onLoad: () => {},
    parseOptionalPrice,
    createOperationId: () => 'record_validation_0001',
    createRecord: payload => calls.push(payload),
    updateRecord: (_, payload) => calls.push(payload),
    uni: { showToast: ({ title }) => toasts.push(title) }
  })
  Object.assign(form, { teaName: '西湖龙井', category: '绿茶', acquisitionMethod: '线上购买', price: '12.' })
  await submit()
  recordId.value = 1
  await submit()

  assert.equal(form.price, '12.')
  assert.equal(calls.length, 0)
  assert.equal(toasts.length, 2)
  assert.ok(toasts.every(title => title.includes('请输入有效的价格')))
})

async function loadEditPage({
  initialRecordId = null,
  createRecord = async () => ({ id: 99 }),
  updateRecord = async () => ({ id: initialRecordId }),
  operationIdFactory = prefix => createOperationId(prefix),
  navigateBackFails = false
} = {}) {
  const page = await source('../src/pages/record/edit.vue')
  const script = page.split('<script setup>')[1].split('</script>')[0].replace(/^import .*$/gm, '')
  const calls = {
    created: [], updated: [], operationIdPrefixes: [], toasts: [],
    navigateBack: [], switchTab: []
  }
  const sandbox = {
    ref: value => ({ value }),
    reactive: value => value,
    computed: get => ({ get value() { return get() } }),
    useUserStore: () => ({ isLoggedIn: true }),
    authSessionVersion: { value: 0 }, watch() {}, onUnmounted() {},
    onLoad: () => {},
    parseOptionalPrice,
    createOperationId: prefix => {
      calls.operationIdPrefixes.push(prefix)
      return operationIdFactory(prefix)
    },
    createRecord: async payload => {
      calls.created.push(JSON.parse(JSON.stringify(payload)))
      return createRecord(payload, calls.created.length)
    },
    updateRecord: async (id, payload) => {
      calls.updated.push({ id, payload: JSON.parse(JSON.stringify(payload)) })
      return updateRecord(id, payload, calls.updated.length)
    },
    getRecord: async () => ({}),
    uploadRecordImage: async () => '/uploads/records/test.jpg',
    resolveImageUrl: url => url,
    toStoredImageUrl: url => url,
    uni: {
      showToast: ({ title }) => calls.toasts.push(title),
      navigateBack: options => {
        calls.navigateBack.push(options)
        if (navigateBackFails) options.fail?.()
      },
      switchTab: options => calls.switchTab.push(options.url)
    }
  }
  const pageVm = runInNewContext(
    script + '\n;({ form, recordId, saving, uploading, submitted, operationId, formLocked, submit, leaveAfterSaved })',
    sandbox
  )
  if (initialRecordId !== null) pageVm.recordId.value = initialRecordId
  Object.assign(pageVm.form, {
    teaName: '西湖龙井', category: '绿茶', acquisitionMethod: '线上购买',
    brand: '', price: '12.50', brewTemp: '85', rating: 5, comment: '', images: []
  })
  return { ...pageVm, calls }
}

test('新建成功后页面保持已提交并保持锁定，直接反复调用 submit 也不会再次创建', async () => {
  const page = await loadEditPage({ operationIdFactory: () => 'record_success_0001' })

  await page.submit()

  assert.equal(page.calls.created.length, 1)
  assert.equal(page.calls.created[0].operationId, 'record_success_0001')
  assert.deepEqual(page.calls.operationIdPrefixes, ['record'])
  assert.equal(page.submitted.value, true)
  assert.equal(page.saving.value, false)
  assert.equal(page.formLocked.value, true)
  assert.equal(page.operationId.value, 'record_success_0001')

  await page.submit()
  await page.submit()

  assert.equal(page.calls.created.length, 1)
  assert.equal(page.calls.operationIdPrefixes.length, 1)
})

test('submit 入口自身同时拒绝 saving、uploading、submitted 三种状态', async () => {
  const page = await loadEditPage({ operationIdFactory: () => 'record_guard_000001' })

  page.saving.value = true
  await page.submit()
  assert.equal(page.calls.created.length, 0)
  page.saving.value = false

  page.uploading.value = true
  await page.submit()
  assert.equal(page.calls.created.length, 0)
  page.uploading.value = false

  await page.submit()
  assert.equal(page.calls.created.length, 1)
  assert.equal(page.submitted.value, true)

  await page.submit()
  assert.equal(page.calls.created.length, 1)
})

test('响应丢失后保留原 operationId 重试，成功后才锁定页面', async () => {
  const page = await loadEditPage({
    operationIdFactory: () => 'record_retry_0000001',
    createRecord: async (_payload, attempt) => {
      if (attempt === 1) throw new Error('模拟服务端已保存但响应丢失')
      return { id: 108 }
    }
  })

  await page.submit()
  assert.equal(page.calls.created.length, 1)
  assert.equal(page.submitted.value, false)
  assert.equal(page.saving.value, false)
  assert.equal(page.formLocked.value, false)
  assert.equal(page.operationId.value, 'record_retry_0000001')

  await page.submit()
  assert.equal(page.calls.created.length, 2)
  assert.equal(page.calls.created[0].operationId, 'record_retry_0000001')
  assert.equal(page.calls.created[1].operationId, 'record_retry_0000001')
  assert.equal(page.calls.operationIdPrefixes.length, 1)
  assert.equal(page.submitted.value, true)

  await page.submit()
  assert.equal(page.calls.created.length, 2)
})

test('重新进入新建页才生成新的 operationId，不复用上一次成功操作的 ID', async () => {
  let sequence = 0
  const operationIdFactory = () => `record_page_00000${++sequence}`
  const firstPage = await loadEditPage({ operationIdFactory })
  const secondPage = await loadEditPage({ operationIdFactory })

  await firstPage.submit()
  await secondPage.submit()

  assert.equal(firstPage.calls.created[0].operationId, 'record_page_000001')
  assert.equal(secondPage.calls.created[0].operationId, 'record_page_000002')
  assert.notEqual(firstPage.calls.created[0].operationId, secondPage.calls.created[0].operationId)
})

test('编辑请求不带 operationId，也不生成幂等标识，编辑成功后同样不能再提交', async () => {
  const page = await loadEditPage({ initialRecordId: 42 })

  await page.submit()

  assert.equal(page.calls.updated.length, 1)
  assert.equal(page.calls.updated[0].id, 42)
  assert.equal(Object.hasOwn(page.calls.updated[0].payload, 'operationId'), false)
  assert.equal(page.calls.created.length, 0)
  assert.equal(page.calls.operationIdPrefixes.length, 0)
  assert.equal(page.submitted.value, true)

  await page.submit()
  assert.equal(page.calls.updated.length, 1)
})

test('已保存但页面返回失败时只提供返回列表，不再次提交', async () => {
  const page = await loadEditPage({ navigateBackFails: true })

  await page.submit()
  assert.equal(page.calls.created.length, 1)
  assert.equal(page.submitted.value, true)

  page.leaveAfterSaved()

  assert.equal(page.calls.navigateBack.length, 1)
  assert.deepEqual(page.calls.switchTab, ['/pages/record/list'])
  assert.equal(page.calls.created.length, 1)

  page.leaveAfterSaved()
  await page.submit()
  assert.equal(page.calls.created.length, 1)
})

test('保存后锁定不依赖定时器，页面没有自动跳转的延时或卸载后的提交入口', async () => {
  const page = await source('../src/pages/record/edit.vue')

  assert.doesNotMatch(page, /\bsetTimeout\b|\bsetInterval\b/)
  assert.match(page, /v-if="submitted"[^>]*class="saved-card"/)
  assert.match(page, /v-if="submitted"[^>]*class="return-button"[^>]*@tap="leaveAfterSaved"/)
  assert.match(page, /if \(!submitted\.value\) return/)
})
