import { createApp } from 'vue';
import { createPinia } from 'pinia';
import App from './App.vue';
import router, { recoverFromStaleChunk } from './router';
import './styles/main.css';

window.addEventListener('vite:preloadError', (event) => {
  event.preventDefault();
  recoverFromStaleChunk();
});

const app = createApp(App);
app.use(createPinia());
app.use(router);
app.mount('#app');
