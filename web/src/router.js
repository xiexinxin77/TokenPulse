import { createRouter, createWebHistory } from 'vue-router'
import OverviewView from './views/OverviewView.vue'
import PlaceholderView from './views/PlaceholderView.vue'

const routes = [
  { path: '/', redirect: '/overview' },
  { path: '/overview', name: 'overview', component: OverviewView },
  {
    path: '/requests',
    name: 'requests',
    component: PlaceholderView,
    props: { title: '请求日志', milestone: 'M5' }
  },
  {
    path: '/sessions',
    name: 'sessions',
    component: PlaceholderView,
    props: { title: '会话列表', milestone: 'M5' }
  },
  {
    path: '/sources',
    name: 'sources',
    component: PlaceholderView,
    props: { title: '数据源与解析器', milestone: 'M5' }
  },
  {
    path: '/pricing',
    name: 'pricing',
    component: PlaceholderView,
    props: { title: '模型价格表', milestone: 'M5' }
  },
  { path: '/:pathMatch(.*)*', redirect: '/overview' }
]

const router = createRouter({
  history: createWebHistory(),
  routes
})

export default router
