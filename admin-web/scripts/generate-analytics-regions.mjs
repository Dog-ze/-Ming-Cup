import { readFile, writeFile, mkdir } from 'node:fs/promises'

const source = new URL('../../backend/src/main/resources/analytics/regions.json', import.meta.url)
const target = new URL('../src/assets/analytics-regions.json', import.meta.url)
const dictionary = JSON.parse(await readFile(source, 'utf8'))
if (!Array.isArray(dictionary.regions) || !dictionary.regions.length) throw new Error('后端地区字典格式异常')

const regions = dictionary.regions.map(({ provinceCode, provinceName, cityCode, cityName }) =>
  ({ provinceCode, provinceName, cityCode, cityName }))
const codes = new Set()
for (const row of regions) {
  if (!/^\d{2}0000$/.test(row.provinceCode) || !/^\d{6}$/.test(row.cityCode)
    || !row.provinceName || !row.cityName || codes.has(row.cityCode)) {
    throw new Error(`地区字典记录异常：${row.cityCode}`)
  }
  codes.add(row.cityCode)
}
await mkdir(new URL('../src/assets/', import.meta.url), { recursive: true })
await writeFile(target, JSON.stringify(regions, null, 2) + '\n', 'utf8')
console.log(`地区字典生成成功，共 ${regions.length} 条城市记录`)
