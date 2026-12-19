<template>
  <RouterView v-slot="{ Component, route }">
    <component :is="Component" :key="route.meta.adminSession?.sessionVersion" />
  </RouterView>
</template>
