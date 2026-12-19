import { defineStore } from 'pinia'

const STORAGE_KEY = 'guest_location'

function hasCoordinates({ longitude, latitude }) {
  return Number.isFinite(longitude) && Math.abs(longitude) <= 180 &&
    Number.isFinite(latitude) && Math.abs(latitude) <= 90
}

export const useLocationStore = defineStore('location', {
  state: () => ({
    ownerId: null,
    ownerPending: false,
    revision: 0,
    city: '北京市',
    province: null,
    locationSource: 'UNKNOWN',
    displayLabel: '北京市',
    locationConfirmed: false,
    longitude: null,
    latitude: null,
    coordinateSystem: 'gcj02'
  }),

  actions: {
    storageKey() {
      return this.ownerId == null ? STORAGE_KEY : 'user_location:' + this.ownerId
    },

    resetSession(loggedIn) {
      this.ownerId = null
      this.ownerPending = loggedIn === true
      this.restore()
    },

    setOwner(id) {
      if (id == null) return
      const owner = String(id)
      if (this.ownerId === owner && !this.ownerPending) return
      this.ownerId = owner
      this.ownerPending = false
      this.restore()
    },

    restore() {
      const saved = this.ownerPending ? null : uni.getStorageSync(this.storageKey())
      this.revision++
      this.clearAnalyticsRegion()
      this.city = this.displayLabel = '北京市'
      this.locationConfirmed = false
      this.longitude = this.latitude = null
      this.coordinateSystem = 'gcj02'
      if (saved?.city) {
        this.city = saved.city
        this.longitude = saved.longitude ?? null
        this.latitude = saved.latitude ?? null
        this.locationConfirmed = saved.locationConfirmed === true ||
          (saved.locationConfirmed == null && hasCoordinates(saved))
        // 兼容旧缓存：旧版本没有展示名称时，直接显示真实城市。
        this.displayLabel = saved.displayLabel || saved.city
        // 旧缓存没有坐标类型时，按 App/小程序常用的 GCJ-02 处理。
        this.coordinateSystem = saved.coordinateSystem || 'gcj02'
        if (saved.locationConfirmed === true) {
          if (saved.locationSource === 'MANUAL' || saved.locationSource === 'CONFIRMED_PROFILE') {
            this.locationSource = saved.locationSource
            this.province = saved.province ?? null
          } else if (saved.locationSource === 'GPS' && hasCoordinates(saved)) {
            this.locationSource = 'GPS'
          }
        }
      }
    },

    clearAnalyticsRegion() {
      this.province = null
      this.locationSource = 'UNKNOWN'
    },

    setLocation(location) {
      this.revision++
      // 注册时自动写入的北京市没有坐标，不能作为已确认地点。
      this.locationConfirmed = location.locationConfirmed === true ||
        (location.locationConfirmed == null && (hasCoordinates(location) ||
          Boolean(location.city && !['北京', '北京市', '当前位置'].includes(location.city))))
      this.city = location.city
      this.province = location.province ?? null
      this.locationSource = location.locationSource === 'MANUAL' ? 'MANUAL' :
        location.locationSource === 'GPS' && hasCoordinates(location) ? 'GPS' :
          location.locationSource === 'CONFIRMED_PROFILE' && location.locationConfirmed === true
            ? 'CONFIRMED_PROFILE' : 'UNKNOWN'
      this.displayLabel = location.displayLabel || location.city
      this.longitude = location.longitude ?? null
      this.latitude = location.latitude ?? null
      this.coordinateSystem = location.coordinateSystem || 'gcj02'
      if (this.ownerPending) return
      uni.setStorageSync(this.storageKey(), {
        city: this.city,
        province: this.province,
        locationSource: this.locationSource,
        locationConfirmed: this.locationConfirmed,
        displayLabel: this.displayLabel,
        longitude: this.longitude,
        latitude: this.latitude,
        coordinateSystem: this.coordinateSystem
      })
    }
  }
})
