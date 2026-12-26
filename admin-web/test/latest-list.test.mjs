import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { runInNewContext } from 'node:vm'

for (const [view, load, api] of [
  ['tea/TeaKnowledgeView', 'loadTeas', 'getTeaPage'],
  ['stores/StoreManagementView', 'loadStores', 'getStorePage'],
  ['pairing/PairingRuleView', 'loadRules', 'getPairingRulePage'],
  ['logs/OperationLogView', 'loadLogs', 'getOperationLogs']
]) {
  test(view + ' 只展示最后一次查询，忽略旧请求的结果和异常', async () => {
    const source = await readFile(new URL('../src/views/' + view + '.vue', import.meta.url), 'utf8')
    const fn = source.match(new RegExp('async function ' + load + '[^]*?\\n}'))[0]
    const requests = []
    const errors = []
    const table = {}, total = {}, loading = {}
    const run = runInNewContext(fn + '\n' + load, {
      listRequest: 0, table, rows: table, total, loading, errorMessage: {},
      page: {}, pageSize: {}, filters: { keyword: '' }, queryParams: () => ({}),
      [api]: () => {
        const request = Promise.withResolvers()
        requests.push(request)
        return request.promise
      },
      isCanceledAdminRequest: () => false, ElMessage: { error: e => errors.push(e) }
    })
    const first = run(), second = run(), last = run()
    requests[1].reject(Error('过期错误'))
    await second
    assert.equal(loading.value, true)
    assert.deepEqual(errors, [])
    requests[2].resolve({ list: ['白茶'], total: 1 })
    await last
    requests[0].resolve({ list: ['龙井'], total: 2 })
    await first
    assert.deepEqual(table.value, ['白茶'])
    assert.equal(total.value, 1)
    assert.equal(loading.value, false)
  })
}
