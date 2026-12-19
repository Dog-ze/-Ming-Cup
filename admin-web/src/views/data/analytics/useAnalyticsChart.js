import * as echarts from 'echarts'
import { onBeforeUnmount, ref, watch } from 'vue'

// 每个图表容器保留一个实例；空状态切换时释放实例，隐藏期间延迟应用最新数据。
export function useAnalyticsChart(option) {
  const chartElement = ref(null)
  let chart
  let observer
  let frame
  let dirty = true

  function draw() {
    frame = undefined
    const element = chartElement.value
    if (!element || !element.clientWidth || !element.clientHeight || !option.value) return
    if (!chart) {
      chart = echarts.init(element)
    } else if (chart.getWidth() !== element.clientWidth || chart.getHeight() !== element.clientHeight) {
      chart.resize()
    }
    if (dirty) {
      chart.setOption(option.value, { notMerge: true })
      dirty = false
    }
  }

  function schedule() {
    if (chartElement.value && frame === undefined) frame = requestAnimationFrame(draw)
  }

  function release() {
    observer?.disconnect()
    observer = undefined
    window.removeEventListener('resize', schedule)
    if (frame !== undefined) cancelAnimationFrame(frame)
    frame = undefined
    chart?.dispose()
    chart = undefined
    dirty = true
  }

  watch(chartElement, (element) => {
    release()
    if (!element) return
    if (typeof ResizeObserver !== 'undefined') {
      observer = new ResizeObserver(schedule)
      observer.observe(element)
    }
    window.addEventListener('resize', schedule)
    schedule()
  }, { flush: 'post' })

  watch(option, () => {
    dirty = true
    schedule()
  }, { flush: 'post' })

  onBeforeUnmount(release)
  return chartElement
}
