import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { runInNewContext } from 'node:vm'

const read = path => readFile(new URL(path, import.meta.url), 'utf8')
const storeSource = await read('../src/store/location.js')
// 只替换 Pinia 的注册器，执行真实的位置仓库 state/actions。
const testSource = storeSource.replace("import { defineStore } from 'pinia'", `
  const defineStore = (name, options) => () => Object.assign(options.state(), options.actions)
`)
const { useLocationStore } = await import(
  'data:text/javascript;base64,' + Buffer.from(testSource).toString('base64')
)

test('默认城市、旧缓存和账号切换不会冒充真实地区；手选和定位有不同来源', () => {
  const originalUni = globalThis.uni
  const cache = new Map()
  globalThis.uni = {
    getStorageSync: key => cache.get(key),
    setStorageSync: (key, value) => cache.set(key, value)
  }
  try {
    const store = useLocationStore()
    assert.equal(store.locationSource, 'UNKNOWN')
    store.setLocation({ city: '北京市', locationSource: 'MANUAL', province: '北京市' })
    assert.equal(store.locationSource, 'MANUAL')
    assert.equal(store.province, '北京市')
    store.clearAnalyticsRegion()
    assert.equal(store.locationSource, 'UNKNOWN')
    assert.equal(store.province, null)
    store.setLocation({ city: '苏州市', locationSource: 'GPS', longitude: 120, latitude: 31, coordinateSystem: 'wgs84' })
    assert.equal(store.locationSource, 'GPS')
    assert.equal(store.coordinateSystem, 'wgs84')
    const restored = useLocationStore()
    restored.restore()
    assert.equal(restored.city, '苏州市')
    assert.equal(restored.locationSource, 'GPS')
    assert.equal(restored.coordinateSystem, 'wgs84')
    restored.setLocation({ city: '苏州市', locationSource: 'GPS', longitude: null, latitude: 31 })
    assert.equal(restored.locationSource, 'UNKNOWN')
    restored.setLocation({
      city: '泉州市', province: '福建省', locationSource: 'CONFIRMED_PROFILE', locationConfirmed: true
    })
    assert.equal(restored.locationSource, 'CONFIRMED_PROFILE')
    restored.setLocation({
      city: '北京市', locationSource: 'CONFIRMED_PROFILE', locationConfirmed: false
    })
    assert.equal(restored.locationSource, 'UNKNOWN')
  } finally {
    globalThis.uni = originalUni
  }
})

test('首页发送来源和省份，保留账号隔离及采集开关；城市标识不依赖重复编码', async () => {
  const home = await read('../src/pages/home/home.vue')
  const picker = await read('../src/components/city-picker/city-picker.vue')
  const api = await read('../src/api/analytics.js')
  assert.match(home, /locationSource: locationStore\.locationSource/)
  assert.match(home, /requestData\.province = locationStore\.province/)
  assert.match(home, /locationSource: 'GPS'/)
  assert.match(await read('../src/App.vue'), /watch\(authSessionVersion, \(\) => userStore\.resetProfileForSession\(\)/)
  assert.match(home, /session === authSessionVersion\.value/)
  assert.match(home, /await updateAnalyticsPreference\(enabled\)/)
  assert.match(picker, /locationSource: 'MANUAL'/)
  assert.match(picker, /city\.name === selectedCity\?\.name/)
  assert.match(api, /url: '\/api\/user\/analytics-preference'/)
})

test('confirmed manual city survives restart, but cannot leak into another account or guest', () => {
  const originalUni = globalThis.uni
  const cache = new Map()
  globalThis.uni = { getStorageSync: key => cache.get(key), setStorageSync: (key,value) => cache.set(key,value) }
  try {
    const store = useLocationStore()
    store.setOwner(101)
    store.setLocation({ city: '苏州市', province: '江苏省', locationSource: 'MANUAL', locationConfirmed: true })
    const restarted = useLocationStore()
    restarted.setOwner(101)
    assert.equal(restarted.locationSource,'MANUAL')
    assert.equal(restarted.province,'江苏省')
    restarted.resetSession(true)
    assert.equal(restarted.locationSource,'UNKNOWN')
    restarted.setOwner(102)
    assert.equal(restarted.city,'北京市')
    assert.equal(restarted.locationSource,'UNKNOWN')
    restarted.resetSession(false)
    assert.equal(restarted.locationSource,'UNKNOWN')
    restarted.setOwner(101)
    assert.equal(restarted.city,'苏州市')
  } finally { globalThis.uni = originalUni }
})

test('late profile response cannot replace a newly logged in account', async () => {
  const source = (await read('../src/store/user.js')).replace(/^import .*$/gm,'').replace(/^export /gm,'')
  const version = { value: 1 }
  let finish
  const cache = new Map()
  const context = {
    defineStore: (_,options) => () => Object.assign(options.state(),options.actions,{isLoggedIn:true}),
    authSessionVersion: version,
    getProfile: () => new Promise(resolve => { finish = resolve }),
    useLocationStore: () => ({setOwner(){},resetSession(){}}),
    uni: { setStorageSync:(key,value)=>cache.set(key,value), removeStorageSync:key=>cache.delete(key) }
  }
  const user = runInNewContext(source+'\nuseUserStore()',context)
  const old = user.refreshProfile()
  version.value++
  user.setProfile({id:2,city:'南京市'})
  finish({id:1,city:'苏州市'})
  assert.equal(await old,null)
  assert.equal(user.profile.id,2)
  assert.equal(cache.get('user').id,2)
})

test('old city recommendations are cleared even when new request fails', async () => {
  const home = await read('../src/pages/home/home.vue')
  const code = home.slice(home.indexOf('async function loadRecommend(change = false)'),home.indexOf('async function loadAnalyticsPreference()'))
  const state = {
    contextKey: { value: 'new' }, requestedContext: 'old', changingBatch: { value: false },
    resetBatch() { state.recommendData.value = null },
    weatherRequestVersion: { value: 0 }, weatherLoading: { value: false }, loadWeather: async () => {},
    profileLocationSyncCount:0,recommendRequestVersion:{value:1},recommendLoading:{value:false},
    recommendError:{value:false},recommendData:{value:{recommendations:[{teaId:1}]}},
    locationStore:{city:'南京市',locationSource:'MANUAL',province:'江苏省',longitude:null,latitude:null},
    getRecommend:async()=>{throw Error('network')},loadFavoriteStatus:async()=>{}
  }
  await runInNewContext(code+'\nloadRecommend()',state)
  assert.equal(state.recommendData.value,null)
  assert.equal(state.recommendError.value,true)
  assert.equal(state.recommendLoading.value,false)
})

test('资料同步、资料保存和附近定位使用正确的已确认来源', async () => {
  const home = await read('../src/pages/home/home.vue')
  const profile = await read('../src/pages/profile/profile.vue')
  const nearby = await read('../src/pages/pairing/nearby.vue')
  const favorite = await read('../src/api/favorite.js')
  assert.match(home, /locationSource: 'CONFIRMED_PROFILE'/)
  assert.match(home, /if \(profileLocationSyncCount > 0\) return/)
  assert.match(profile, /locationSource: 'CONFIRMED_PROFILE'/)
  assert.match(nearby, /locationSource: 'GPS'/)
  assert.match(favorite, /locationSource === 'CONFIRMED_PROFILE'/)
})
