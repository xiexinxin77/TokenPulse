import { createRouter, createWebHistory } from 'vue-router'
import OverviewView from './views/OverviewView.vue'
import PricingView from './views/PricingView.vue'
import RequestsView from './views/RequestsView.vue'
import SessionsView from './views/SessionsView.vue'
import SourcesView from './views/SourcesView.vue'

const routes = [
  { path: '/', redirect: '/overview' },
  { path: '/overview', name: 'overview', component: OverviewView },
  { path: '/requests', name: 'requests', component: RequestsView },
  { path: '/sessions', name: 'sessions', component: SessionsView },
  { path: '/sources', name: 'sources', component: SourcesView },
  { path: '/pricing', name: 'pricing', component: PricingView },
  { path: '/:pathMatch(.*)*', redirect: '/overview' }
]

const router = createRouter({
  history: createWebHistory(),
  routes
})

export default router
