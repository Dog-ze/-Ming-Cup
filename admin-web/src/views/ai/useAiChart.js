import * as echarts from 'echarts'
import { onBeforeUnmount, ref, watch } from 'vue'

// 模板引用随空状态切换。每个容器只保留一个实例，隐藏时延迟应用最新数据。
export function useAiChart(option, onClick = null) {
  const chartElement = ref(null)
  let chart
  let observer
  let frame
  let dirty = true

  function handleClick(event) {
    if (!chart || dirty || event?.componentType !== 'series') return
    if (Number.isInteger(event.dataIndex) && event.dataIndex >= 0) onClick(event)
  }

  function draw() {
    frame = undefined
    const el = chartElement.value
    if (!el || !el.clientWidth || !el.clientHeight || !option.value) return
    if (!chart) {
      chart = echarts.init(el)
      if (onClick) chart.on('click', handleClick)
    } else if (chart.getWidth() !== el.clientWidth || chart.getHeight() !== el.clientHeight) chart.resize()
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
    if (onClick) chart?.off('click', handleClick)
    chart?.dispose()
    chart = undefined
    dirty = true
  }

  watch(chartElement, el => {
    release()
    if (!el) return
    if (typeof ResizeObserver !== 'undefined') {
      observer = new ResizeObserver(schedule)
      observer.observe(el)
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
