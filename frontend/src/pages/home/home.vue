<template>
  <view class="home-page">
    <view class="page-header">
      <view>
        <text class="eyebrow">今日一品</text>
        <text class="title">以今日天气，选一盏好茶</text>
      </view>

      <view class="location-actions">
        <text class="city-button" @tap="chooseCity">
          {{ displayCity }}⌄
        </text>
        <text class="location-button" @tap="useCurrentLocation">
          {{ locating ? '定位中…' : '定位' }}
        </text>
      </view>
    </view>

    <view class="weather-card">
      <view class="weather-main">
        <view>
          <text class="weather-label">{{ weatherTitle }}</text>
          <text class="temperature">
            {{ weather ? `${weather.temperature}°C` : '--' }}
          </text>
          <text class="weather-text">
            {{ weather?.weatherText || '正在获取天气' }}
          </text>
        </view>

        <view class="weather-mark">
          <image
            class="weather-logo"
            src="@/static/images/logo.png"
            mode="aspectFill"
          />
        </view>
      </view>

      <view class="weather-divider"></view>

      <view class="weather-details">
        <view class="weather-detail">
          <text class="detail-label">湿度</text>
          <text class="detail-value">
            {{ weather?.humidity ?? '--' }}%
          </text>
        </view>

        <view class="weather-detail">
          <text class="detail-label">气候</text>
          <text class="detail-value">
            {{ climateText }}
          </text>
        </view>

        <view v-if="updateText" class="weather-detail">
          <text class="detail-label">数据时间</text>
          <text class="detail-value">
            {{ updateText }}
          </text>
        </view>
      </view>

      <view v-if="weather?.source === 'stale_cache'" class="fallback-tip">
        <text>暂无新的天气数据，当前展示上一次可用的天气。</text>
      </view>
      <view v-else-if="weather?.source === 'fallback'" class="fallback-tip">
        <text>天气服务暂不可用，当前为默认天气信息。</text>
      </view>
    </view>

    <view class="recommend-placeholder">
      <view class="recommend-header">
        <text class="section-title">今日茶建议</text>
        <text class="ask-tea-button" @tap="goAiChat">问茶</text>
      </view>
      <text class="section-description">
        {{ recommendDescription }}
      </text>

      <view v-if="isLoggedIn" class="analytics-setting">
        <view class="analytics-setting-info">
          <text class="analytics-setting-title">参与推荐效果统计</text>
          <text class="analytics-setting-description">开启后记录推荐、收藏及取消收藏时的地区和茶叶，用于推荐效果统计，可随时关闭，不影响正常使用。</text>
        </view>
        <switch :checked="analyticsEnabled" :disabled="!analyticsReady || analyticsLoading"
          color="#175b43" @change="handleAnalyticsChange" />
      </view>

      <view v-if="recommendLoading" class="tea-card">
        <view class="tea-icon">茶</view>
        <view class="tea-info">
          <text class="tea-name">正在准备今日茶建议</text>
          <text class="tea-reason">正在为你准备今日茶建议。</text>
        </view>
      </view>
      <view v-for="recommendation in recommendData?.recommendations || []" :key="recommendation.teaId" class="tea-card">
        <image
          v-if="recommendation.imageUrl"
          class="tea-image"
          :src="resolveImageUrl(recommendation.imageUrl)"
          mode="aspectFill"
        />
        <view v-else class="tea-icon tea-icon-fallback">茶</view>
        <view class="tea-info">
          <text class="tea-name">{{ recommendation.name }} · {{ recommendation.category }}</text>
          <text class="tea-reason">{{ recommendation.reason }}</text>
        </view>
        <button
          class="favorite-button"
          :class="{ 'favorite-active': isFavorite(recommendation.teaId) }"
          :disabled="recommendLoading || statusLoading || pendingId !== null"
          @tap.stop="handleFavorite(recommendation.teaId)"
        >
          {{ pendingId === recommendation.teaId ? '保存中' : isLoggedIn && !statusReady ? (statusLoading ? '加载中' : '重试') : isFavorite(recommendation.teaId) ? '★ 已收藏' : '☆ 收藏' }}
        </button>
      </view>
      <text v-if="!recommendLoading && recommendData && !recommendData.recommendations?.length" class="empty-tip">暂未找到合适茶叶。</text>
      <view v-if="recommendError && !recommendLoading" class="empty-tip">
        当前地区推荐加载失败，<text @tap="loadRecommend">点击重试</text>
      </view>
    </view>

    <view v-if="!isLoggedIn" class="guest-card">
      <text class="guest-title">登录后，获得更适合你的推荐</text>
      <text class="guest-description">
        完成饮茶偏好问卷后，推荐会结合你的口味与习惯。
      </text>
      <button class="login-button" @tap="goLogin">去登录</button>
    </view>
    <view v-else-if="recommendData && !recommendData.personalized" class="guest-card">
      <text class="guest-title">完成偏好问卷，获得更贴合的推荐</text>
      <button class="login-button" @tap="goQuestionnaire">填写问卷</button>
    </view>

    <CityPicker
      v-model:visible="cityPickerVisible"
      :current-city="locationStore.city"
      @confirm="selectCity"
    />
    <TeaTabBar />
  </view>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { onHide, onLoad, onPullDownRefresh, onShow } from '@dcloudio/uni-app'
import { getWeather } from '@/api/weather.js'
import { getRecommend } from '@/api/recommend.js'
import { getAnalyticsPreference, updateAnalyticsPreference } from '@/api/analytics.js'
import { useTeaFavorite } from '@/composables/useTeaFavorite.js'
import { authSessionVersion } from '@/utils/auth-session.js'
import { updateProfile } from '@/api/auth.js'
import { reverseGeocode } from '@/api/location.js'
import { getCurrentLocation, getLocationErrorMessage } from '@/utils/location.js'
import CityPicker from '@/components/city-picker/city-picker.vue'
import TeaTabBar from '@/custom-tab-bar/index.vue'
import { resolveImageUrl } from '@/utils/image-url.js'
import { setActiveTabPath } from '@/utils/tab-bar-state.js'
import { useLocationStore } from '@/store/location.js'
import { useUserStore } from '@/store/user.js'

const locationStore = useLocationStore()
const userStore = useUserStore()

// 当前天气数据。刚进入页面时没有数据，所以是 null。
const weather = ref(null)
const weatherLoading = ref(false)
// 只有最新城市的天气请求可以更新页面，避免旧请求晚到后覆盖新城市。
const weatherRequestVersion = ref(0)
const recommendData = ref(null)
const recommendLoading = ref(false)
const recommendError = ref(false)
const analyticsEnabled = ref(false)
const analyticsReady = ref(false)
const analyticsLoading = ref(false)
let analyticsRequestVersion = 0
let profileLocationSyncCount = 0
// 每次切换城市都会增加编号，只有最新城市的推荐结果可以写入页面。
const recommendRequestVersion = ref(0)
const { isFavorite, statusReady, statusLoading, pendingId, loadFavoriteStatus, toggleFavorite } =
  useTeaFavorite(() => recommendData.value?.recommendations || [])

// 首次资料与天气加载完成后，才允许 onShow 再次刷新天气。
const initialized = ref(false)

// 控制“省份 → 城市”选择弹窗。
const cityPickerVisible = ref(false)
const locating = ref(false)
let locationAttempt = 0

// 页面上显示的城市：优先显示刚刚选择的城市，不需要等待天气接口返回。
const displayCity = computed(() => {
  return locationStore.displayLabel || locationStore.city || weather.value?.city || '北京市'
})

// 是否已登录。
const isLoggedIn = computed(() => userStore.isLoggedIn)

// 城市弹窗确认后会直接更新位置仓库；首页据此重新加载天气。
watch(
  () => [locationStore.city, locationStore.province, locationStore.longitude,
    locationStore.latitude, locationStore.locationSource, locationStore.coordinateSystem],
  () => {
    if (initialized.value || locationStore.locationSource === 'MANUAL' || locationStore.locationSource === 'GPS') {
      weather.value = null
      recommendData.value = null
      loadWeather()
      loadRecommend()
    }
  }
)

// 将给推荐功能使用的英文气候标签，转换成用户能看懂的中文。
const climateText = computed(() => {
  const climateTag = weather.value?.climateTag

  const climateMap = {
    hot_humid: '闷热潮湿',
    hot: '炎热',
    cold: '寒冷',
    mild: '温和'
  }

  return climateMap[climateTag] || '--'
})

const recommendDescription = computed(() => {
  if (recommendData.value?.personalized) return '已结合你的饮茶偏好，为你挑选今日茶。'
  return recommendData.value?.weatherReliable === true ? '根据当地天气挑选今日适饮茶。' : '为你挑选今日适饮茶。'
})

const weatherTitle = computed(() => {
  if (weather.value?.source === 'fallback') return '默认天气'
  if (weather.value?.source === 'stale_cache') return '历史天气'
  return weather.value ? '此刻天气' : '天气'
})

const updateText = computed(() => {
  if (weather.value?.source === 'fallback' || !weather.value?.updatedAt) return ''
  const timestamp = Date.parse(weather.value.updatedAt)
  if (!Number.isFinite(timestamp)) return ''
  const beijingTime = new Date(timestamp + 8 * 60 * 60 * 1000)
  return beijingTime.toISOString().slice(5, 16).replace('T', ' ')
})

/*
 * 页面第一次创建时：
 * 1. 读取游客上次手选的城市。
 * 2. 如果已经登录，则读取个人资料中的城市和坐标。
 */
onLoad(async () => {
  locationStore.restore()
  await syncProfileLocation()
  await loadAnalyticsPreference()
  await Promise.all([loadWeather(), loadRecommend()])
  initialized.value = true
})

/*
 * 每次回到“今日一品”页面时刷新天气。
 * 例如用户在个人页修改城市，回来后天气会重新加载。
 */
onShow(async () => {
  setActiveTabPath('/pages/home/home')

  if (initialized.value) {
    if (!analyticsLoading.value) loadAnalyticsPreference()
    if (isLoggedIn.value && locationStore.locationSource === 'UNKNOWN'
        && profileLocationSyncCount === 0) {
      const session = authSessionVersion.value
      profileLocationSyncCount++
      try {
        await syncProfileLocation()
      } finally {
        if (session === authSessionVersion.value) profileLocationSyncCount = 0
      }
      if (session !== authSessionVersion.value) return
    }
    loadWeather()
    loadRecommend()
  }
})

/*
 * 用户下拉页面时刷新天气。
 * 无论成功或失败，都必须停止下拉动画。
 */
onPullDownRefresh(async () => {
  try {
    await Promise.all([loadWeather(), loadRecommend()])
  } finally {
    uni.stopPullDownRefresh()
  }
})

/*
 * 如果用户已经登录：
 * 从后端读取最新个人资料，
 * 并将其中的城市、经纬度作为首页默认地区。
 */
async function syncProfileLocation() {
  if (!userStore.isLoggedIn) return
  const session = authSessionVersion.value

  try {
    const profile = await userStore.refreshProfile()

    if (session !== authSessionVersion.value) return
    if (profile?.city && locationStore.locationSource === 'UNKNOWN') {
      locationStore.setLocation({
        city: profile.city,
        displayLabel: profile.city,
        longitude: profile.longitude,
        latitude: profile.latitude,
        locationSource: 'CONFIRMED_PROFILE',
        locationConfirmed: Boolean(profile.confirmedProvinceCode && profile.confirmedCityCode)
      })
    }
  } catch {
    // 刷新失败不在这里退出登录：网络短暂失败时保留登录态；
    // 若后端返回 401/40101，由 request.js 统一清除本地登录信息。
    // 首页仍可继续按游客方式显示天气。
  }
}

/*
 * 根据当前城市或坐标请求天气。
 */
async function loadWeather() {
  if (profileLocationSyncCount > 0) return
  const requestVersion = ++weatherRequestVersion.value
  weatherLoading.value = true

  try {
    let requestData

    // 有经纬度时优先按坐标查天气。
    if (
      locationStore.longitude !== null &&
      locationStore.latitude !== null
    ) {
      requestData = {
        city: locationStore.city,
        longitude: locationStore.longitude,
        latitude: locationStore.latitude
      }
    } else {
      // 没有坐标时按城市查询。
      requestData = {
        city: locationStore.city
      }
    }

    const result = await getWeather(requestData)

    // 切换城市后，旧请求即使最后返回也不能覆盖新城市天气。
    if (requestVersion === weatherRequestVersion.value) {
      weather.value = result
    }
  } catch {
    // 仅最新请求才提示错误，避免旧城市请求失败干扰当前城市。
    if (requestVersion === weatherRequestVersion.value) {
      if (weather.value?.source === 'open-meteo') {
        weather.value = { ...weather.value, source: 'stale_cache' }
      }
      uni.showToast({
        title: '天气暂时无法更新',
        icon: 'none'
      })
    }
  } finally {
    if (requestVersion === weatherRequestVersion.value) {
      weatherLoading.value = false
    }
  }
}

async function loadRecommend() {
  if (profileLocationSyncCount > 0) return
  // 不拦截新请求：用户切换城市后，必须立刻按新城市重新查询。
  const requestVersion = ++recommendRequestVersion.value
  recommendLoading.value = true
  recommendData.value = null
  recommendError.value = false

  // 在发请求前保存当前地点，避免等待期间城市又被切换。
  const requestData = {
    city: locationStore.city,
    locationSource: locationStore.locationSource || 'UNKNOWN',
    coordinateSystem: locationStore.coordinateSystem || 'gcj02'
  }
  if (locationStore.province) requestData.province = locationStore.province
  if (locationStore.longitude !== null && locationStore.latitude !== null) {
    requestData.longitude = locationStore.longitude
    requestData.latitude = locationStore.latitude
  }

  try {
    const result = await getRecommend(requestData)

    // 旧城市的请求即使后返回，也不能覆盖新城市的推荐内容。
    if (requestVersion === recommendRequestVersion.value) {
      recommendData.value = result
      await loadFavoriteStatus()
    }
  } catch {
    if (requestVersion === recommendRequestVersion.value) recommendError.value = true
  } finally {
    // 只有最后一次请求才能关闭加载状态。
    if (requestVersion === recommendRequestVersion.value) {
      recommendLoading.value = false
    }
  }
}

async function loadAnalyticsPreference() {
  const version = ++analyticsRequestVersion
  const session = authSessionVersion.value
  const sameRequest = () => version === analyticsRequestVersion && session === authSessionVersion.value
  analyticsReady.value = false
  if (!isLoggedIn.value) {
    analyticsEnabled.value = false
    analyticsLoading.value = false
    return
  }
  analyticsLoading.value = true
  try {
    const result = await getAnalyticsPreference()
    if (sameRequest()) {
      analyticsEnabled.value = result.enabled === true
      analyticsReady.value = true
    }
  } catch {
    if (sameRequest()) analyticsReady.value = false
  } finally {
    if (sameRequest()) analyticsLoading.value = false
  }
}

async function handleAnalyticsChange(event) {
  if (!isLoggedIn.value || analyticsLoading.value || !analyticsReady.value) return
  const enabled = event.detail.value === true
  const oldValue = analyticsEnabled.value
  const session = authSessionVersion.value
  const version = ++analyticsRequestVersion
  const sameRequest = () => version === analyticsRequestVersion && session === authSessionVersion.value
  analyticsLoading.value = true
  analyticsEnabled.value = enabled
  try {
    const result = await updateAnalyticsPreference(enabled)
    if (sameRequest()) {
      analyticsEnabled.value = result.enabled === true
      if (analyticsEnabled.value) await loadRecommend()
    }
  } catch {
    if (sameRequest()) analyticsEnabled.value = oldValue
  } finally {
    if (sameRequest()) analyticsLoading.value = false
  }
}

watch(authSessionVersion, () => {
  analyticsRequestVersion++
  recommendRequestVersion.value++
  weatherRequestVersion.value++
  weather.value = null
  analyticsEnabled.value = false
  analyticsReady.value = false
  analyticsLoading.value = false
  recommendData.value = null
  recommendLoading.value = false
  recommendError.value = false
  const session = authSessionVersion.value
  profileLocationSyncCount = 0
  if (initialized.value && isLoggedIn.value) {
    profileLocationSyncCount = 1
    loadAnalyticsPreference()
    void syncProfileLocation().finally(() => {
      if (!initialized.value) return
      if (session === authSessionVersion.value && isLoggedIn.value) {
        profileLocationSyncCount = 0
        loadWeather()
        loadRecommend()
      }
    })
  } else {
    if (initialized.value) {
      loadWeather()
      loadRecommend()
    }
  }
}, { flush: 'sync' })

function handleFavorite(teaId) {
  if (!isLoggedIn.value) return goLogin()
  if (!recommendLoading.value) toggleFavorite(teaId)
}

// 离开首页或手动选城市后，不再处理之前的定位结果。
function cancelLocationAttempt() {
  locationAttempt++
  locating.value = false
}

onHide(cancelLocationAttempt)

function chooseCity() {
  cancelLocationAttempt()
  cityPickerVisible.value = true
}

/*
 * 用户确认手动选择的城市。
 */
async function selectCity(city) {
  const session = authSessionVersion.value
  cityPickerVisible.value = false

  locationStore.setLocation({
    city: city.name,
    province: city.province ?? null,
    locationSource: 'MANUAL',
    locationConfirmed: true,
    displayLabel: city.name,
    longitude: city.longitude,
    latitude: city.latitude
  })
  const revision = locationStore.revision

  /*
   * 已登录用户：把新城市保存到个人资料。
   * 游客：只保存在手机本地。
   */
  if (userStore.isLoggedIn && userStore.profile) {
    try {
      const updatedProfile = await updateProfile({
        city: city.name,
        province: city.province,
        locationSource: 'MANUAL',
        longitude: city.longitude,
        latitude: city.latitude
      })

      if (session === authSessionVersion.value && revision === locationStore.revision) userStore.setProfile(updatedProfile)
    } catch {
      uni.showToast({
        title: '城市保存失败，但仍可查看天气',
        icon: 'none'
      })
    }
  }
}

/*
 * 用户主动点击“定位”时调用。
 */
async function useCurrentLocation() {
  if (locating.value) return
  locating.value = true
  const attempt = ++locationAttempt
  const session = authSessionVersion.value
  const startRevision = locationStore.revision
  const current = () => attempt === locationAttempt && session === authSessionVersion.value
    && startRevision === locationStore.revision
  let location, city, timer
  try {
    // 浏览器等待权限时也要能退出，避免定位按钮一直转圈。
    const timeout = new Promise((_, reject) => {
      timer = setTimeout(() => reject(new Error('timeout')), 8000)
    })
    location = await Promise.race([getCurrentLocation(), timeout])
    if (!current()) return
    city = location.city || await Promise.race([reverseGeocode(location.longitude, location.latitude), timeout])
    if (!city) throw new Error('city unavailable')
  } catch (error) {
    if (current()) uni.showModal({
      title: '暂时无法定位',
      content: getLocationErrorMessage(error),
      confirmText: '选择城市',
      cancelText: '保持原样',
      success: ({ confirm }) => { if (confirm && current()) chooseCity() }
    })
    return
  } finally {
    clearTimeout(timer)
    if (attempt === locationAttempt) locating.value = false
  }
  if (!current()) return
  try {
    locationStore.setLocation({
      city,
      displayLabel: location.displayLabel || city,
      longitude: location.longitude,
      latitude: location.latitude,
      coordinateSystem: location.coordinateSystem || 'gcj02',
      locationConfirmed: true,
      locationSource: 'GPS'
    })
    const revision = locationStore.revision

    /*
     * 已登录用户把定位到的城市和坐标保存至资料。
     * 游客只保留本机缓存。
     */
    if (userStore.isLoggedIn && userStore.profile) {
      const updatedProfile = await updateProfile({
        city,
        locationSource: 'GPS',
        coordinateSystem: location.coordinateSystem || 'gcj02',
        longitude: location.longitude,
        latitude: location.latitude
      })

      if (session === authSessionVersion.value && revision === locationStore.revision) userStore.setProfile(updatedProfile)
    }

  } catch {
    if (session === authSessionVersion.value && attempt === locationAttempt) {
      uni.showToast({ title: '位置保存失败，仍可查看天气', icon: 'none' })
    }
  }
}

/*
 * 游客点击后进入登录页。
 */
function goLogin() {
  uni.navigateTo({
    url: '/pages/login/login?redirect=%2Fpages%2Fhome%2Fhome'
  })
}

function goQuestionnaire() {
  // 游客不能填写问卷，先进入登录页；登录完成后会回到首页。
  if (!userStore.isLoggedIn) {
    goLogin()
    return
  }

  uni.navigateTo({ url: '/pages/questionnaire/questionnaire' })
}

function goAiChat() {
  uni.navigateTo({ url: '/pages/ai-chat/chat' })
}
</script>

<style scoped lang="scss">
.home-page {
  min-height: 100vh;
  box-sizing: border-box;
  padding: 48rpx 32rpx calc(208rpx + env(safe-area-inset-bottom));
  background: #faf8f2 url('@/static/images/app-background-tea.png') center top / cover fixed no-repeat;
  color: #26342d;
}

.page-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  margin-bottom: 36rpx;
}

.eyebrow,
.title {
  display: block;
}

.eyebrow {
  color: #8daa98;
  font-size: 24rpx;
  letter-spacing: 2rpx;
}

.title {
  max-width: 420rpx;
  margin-top: 12rpx;
  color: #175b43;
  font-size: 40rpx;
  font-weight: 600;
  line-height: 1.35;
}

.location-actions {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 14rpx;
}

.city-button,
.location-button {
  color: #175b43;
  font-size: 25rpx;
}

.ask-tea-button {
  padding: 8rpx 18rpx;
  border-radius: 20rpx;
  color: #ffffff;
  background: #175b43;
  font-size: 25rpx;
}

.location-button {
  padding: 8rpx 18rpx;
  border-radius: 20rpx;
  background: #e6f1e8;
}

.weather-card,
.recommend-placeholder,
.guest-card {
  box-sizing: border-box;
  border-radius: 24rpx;
  background: #ffffff;
  box-shadow: 0 12rpx 32rpx rgba(38, 52, 45, 0.05);
}

.weather-card {
  padding: 36rpx 32rpx;
  background: linear-gradient(135deg, #e6f1e8 0%, #ffffff 100%);
}

.weather-main {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.weather-label,
.temperature,
.weather-text {
  display: block;
}

.weather-label {
  color: #718578;
  font-size: 25rpx;
}

.temperature {
  margin-top: 14rpx;
  color: #175b43;
  font-size: 72rpx;
  font-weight: 600;
  line-height: 1;
}

.weather-text {
  margin-top: 16rpx;
  color: #52675a;
  font-size: 28rpx;
}

.weather-mark,
.tea-icon {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  color: #ffffff;
  background: #175b43;
  border-radius: 50%;
}

.weather-mark {
  width: 108rpx;
  height: 108rpx;
  font-size: 46rpx;
  overflow: hidden;
}

.weather-logo {
  width: 100%;
  height: 100%;
}

.weather-divider {
  height: 1rpx;
  margin: 34rpx 0 24rpx;
  background: rgba(23, 91, 67, 0.12);
}

.weather-details {
  display: flex;
}

.weather-detail {
  flex: 1;
}

.detail-label,
.detail-value {
  display: block;
}

.detail-label {
  color: #8daa98;
  font-size: 23rpx;
}

.detail-value {
  margin-top: 10rpx;
  color: #26342d;
  font-size: 27rpx;
}

.fallback-tip {
  margin-top: 26rpx;
  padding: 16rpx 20rpx;
  border-radius: 12rpx;
  color: #8f6944;
  background: #fff6e7;
  font-size: 23rpx;
}

.recommend-placeholder {
  padding: 36rpx 32rpx;
  margin-top: 28rpx;
}

.recommend-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.section-title,
.section-description {
  display: block;
}

.section-title {
  color: #175b43;
  font-size: 34rpx;
  font-weight: 600;
}

.section-description {
  margin-top: 14rpx;
  color: #8daa98;
  font-size: 25rpx;
  line-height: 1.65;
}

.tea-card {
  display: flex;
  align-items: center;
  padding: 26rpx 0 0;
  margin-top: 28rpx;
  border-top: 1rpx solid #edf0eb;
}

.tea-icon,
.tea-image {
  width: 72rpx;
  height: 72rpx;
  flex-shrink: 0;
  border-radius: 50%;
  overflow: hidden;
}

.tea-icon {
  font-size: 30rpx;
}

.tea-info {
  flex: 1;
  min-width: 0;
  margin-left: 20rpx;
}

.tea-name,
.tea-reason {
  display: block;
}

.favorite-button {
  flex-shrink: 0;
  width: 144rpx;
  margin: 0 0 0 14rpx;
  padding: 0;
  line-height: 62rpx;
  border-radius: 32rpx;
  border: 1px solid #61927e;
  background: #fff;
  color: #175b43;
  font-size: 25rpx;
}
.favorite-button::after { border: none; }
.favorite-active { background: #e5f3ea; border-color: #e5f3ea; }
.favorite-button[disabled] { opacity: .65; }

.tea-name {
  color: #26342d;
  font-size: 28rpx;
  font-weight: 500;
}

.tea-reason {
  margin-top: 10rpx;
  color: #8daa98;
  font-size: 23rpx;
}

.guest-card {
  padding: 32rpx;
  margin-top: 28rpx;
  text-align: center;
}

.guest-title,
.guest-description {
  display: block;
}

.guest-title {
  color: #26342d;
  font-size: 29rpx;
  font-weight: 600;
}

.guest-description {
  margin-top: 12rpx;
  color: #8daa98;
  font-size: 24rpx;
  line-height: 1.6;
}

.login-button {
  margin-top: 28rpx;
  border: 0;
  border-radius: 14rpx;
  color: #ffffff;
  background: #175b43;
  font-size: 27rpx;
}

.login-button::after {
  border: 0;
}
.analytics-setting {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20rpx;
  padding: 24rpx;
  margin-top: 24rpx;
  background: #f3f7f4;
  border-radius: 24rpx;
}
.analytics-setting-info { flex: 1; min-width: 0; }
.analytics-setting-title {
  display: block;
  color: #175b43;
  font-size: 26rpx;
  font-weight: 600;
}
.analytics-setting-description {
  display: block;
  color: #829389;
  font-size: 22rpx;
  line-height: 1.6;
  margin-top: 8rpx;
}
</style>
