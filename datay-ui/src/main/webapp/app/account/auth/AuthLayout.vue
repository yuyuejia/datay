<template>
  <div class="auth-page">
    <section class="auth-brand-panel" aria-label="DataY 平台介绍">
      <div class="brand-inner">
        <div class="brand-lockup">
          <img class="brand-logo" :src="logoUrl" alt="" width="38" height="38" />
          <span class="brand-text">
            <span class="brand-name">Data<span class="brand-y">Y</span></span>
            <span class="brand-tagline">轻量数据平台</span>
          </span>
        </div>

        <div class="brand-content">
          <h2 class="brand-headline">让数据流动得更简单</h2>
          <p class="brand-desc">从多源数据集成、建模开发到分析应用，一个平台完成数据全链路。</p>

          <ul class="brand-features">
            <li class="brand-feature">
              <span class="brand-feature-icon"><font-awesome-icon icon="database" /></span>
              <span class="brand-feature-text">
                <strong>数据集成</strong>
                <small>多源接入与实时同步</small>
              </span>
            </li>
            <li class="brand-feature">
              <span class="brand-feature-icon"><font-awesome-icon icon="code" /></span>
              <span class="brand-feature-text">
                <strong>数据开发</strong>
                <small>批流任务与可视化编排</small>
              </span>
            </li>
            <li class="brand-feature">
              <span class="brand-feature-icon"><font-awesome-icon icon="chart-line" /></span>
              <span class="brand-feature-text">
                <strong>数据应用</strong>
                <small>指标、看板与智能问数</small>
              </span>
            </li>
          </ul>
        </div>

        <p class="brand-footer">数据集成 · 数据开发 · 数据应用</p>
      </div>
    </section>

    <main class="auth-main">
      <div class="auth-card" :class="{ 'auth-card--wide': props.wide }">
        <div class="auth-mobile-brand">
          <img :src="logoUrl" alt="" width="32" height="32" />
          <span class="auth-mobile-name">Data<span class="auth-mobile-y">Y</span></span>
        </div>
        <slot />
      </div>
    </main>
  </div>
</template>

<script setup lang="ts">
const props = defineProps<{
  wide?: boolean;
}>();

const logoUrl = '/content/images/logo.svg';
</script>

<style scoped>
.auth-page {
  display: grid;
  grid-template-columns: minmax(0, 1.08fr) minmax(0, 0.92fr);
  min-height: 100vh;
  background: #f4f7fb;
}

/* ==========================================================================
   Brand panel
   ========================================================================== */
.auth-brand-panel {
  position: relative;
  overflow: hidden;
  color: #fff;
  background:
    radial-gradient(900px 560px at 92% 112%, rgba(59, 130, 246, 0.36), transparent 62%),
    radial-gradient(640px 480px at 4% -8%, rgba(59, 130, 246, 0.22), transparent 60%),
    linear-gradient(145deg, #081529 0%, #0f2548 55%, #123366 100%);
}

.auth-brand-panel::before {
  content: '';
  position: absolute;
  inset: 0;
  background-image:
    linear-gradient(rgba(148, 197, 255, 0.055) 1px, transparent 1px),
    linear-gradient(90deg, rgba(148, 197, 255, 0.055) 1px, transparent 1px);
  background-size: 48px 48px;
  -webkit-mask-image: radial-gradient(ellipse 85% 75% at 28% 30%, #000 10%, transparent 78%);
  mask-image: radial-gradient(ellipse 85% 75% at 28% 30%, #000 10%, transparent 78%);
  pointer-events: none;
}

.brand-inner {
  position: relative;
  z-index: 1;
  display: flex;
  flex-direction: column;
  height: 100%;
  max-width: 720px;
  padding: 48px 64px 40px;
  box-sizing: border-box;
}

.brand-lockup {
  display: flex;
  align-items: center;
  gap: 12px;
}

.brand-logo {
  display: block;
  width: 38px;
  height: 38px;
  border-radius: 4px;
  filter: drop-shadow(0 6px 16px rgba(37, 99, 235, 0.35));
}

.brand-text {
  display: flex;
  flex-direction: column;
  line-height: 1.15;
}

.brand-name {
  color: #fff;
  font-size: 22px;
  font-weight: 700;
  letter-spacing: 0.4px;
}

.brand-y {
  color: #8ec5ff;
}

.brand-tagline {
  margin-top: 3px;
  color: rgba(210, 226, 255, 0.55);
  font-size: 10px;
  letter-spacing: 0.18em;
  white-space: nowrap;
}

.brand-content {
  max-width: 520px;
  margin: auto 0;
  padding: 48px 0;
}

.brand-headline {
  margin: 0;
  color: #fff;
  font-size: 36px;
  font-weight: 600;
  line-height: 1.3;
  letter-spacing: 0.5px;
}

.brand-desc {
  max-width: 460px;
  margin: 18px 0 0;
  color: rgba(210, 226, 255, 0.66);
  font-size: 14px;
  line-height: 1.9;
}

.brand-features {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 20px;
  max-width: 420px;
  margin: 40px 0 0;
  padding: 0;
  list-style: none;
}

.brand-features::before {
  content: '';
  position: absolute;
  top: 20px;
  bottom: 20px;
  left: 19px;
  width: 1px;
  background: linear-gradient(180deg, rgba(142, 197, 255, 0.35), rgba(142, 197, 255, 0.06));
}

.brand-feature {
  position: relative;
  display: flex;
  align-items: center;
  gap: 14px;
}

.brand-feature-icon {
  position: relative;
  z-index: 1;
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: 38px;
  height: 38px;
  border: 1px solid rgba(126, 166, 255, 0.22);
  border-radius: 4px;
  background: #102a51;
  color: #8ec5ff;
  font-size: 14px;
}

.brand-feature-icon :deep(.svg-inline--fa) {
  padding: 0;
}

.brand-feature-text {
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.brand-feature-text strong {
  color: #eaf3ff;
  font-size: 14px;
  font-weight: 600;
}

.brand-feature-text small {
  color: rgba(210, 226, 255, 0.62);
  font-size: 12.5px;
}

.brand-footer {
  margin: 0;
  color: rgba(210, 226, 255, 0.38);
  font-size: 11px;
  letter-spacing: 0.12em;
}

/* ==========================================================================
   Auth card
   ========================================================================== */
.auth-main {
  display: flex;
  align-items: flex-start;
  justify-content: center;
  padding: 48px 40px;
  overflow-y: auto;
  background:
    radial-gradient(700px 420px at 100% 0%, rgba(37, 99, 235, 0.08), transparent 62%),
    linear-gradient(180deg, var(--el-fill-color-light) 0%, #f2f5fa 100%);
}

.auth-card {
  width: 100%;
  max-width: 420px;
  margin: auto;
  padding: 40px 40px 26px;
  border: 1px solid var(--el-border-color);
  border-radius: 6px;
  background: var(--el-bg-color);
  box-shadow:
    0 24px 60px rgba(15, 29, 69, 0.09),
    0 2px 8px rgba(15, 29, 69, 0.04);
  /* 默认保持可见；动画只做入场过渡，避免动画被禁用/暂停时卡片停在 opacity: 0。 */
  opacity: 1;
  animation: auth-card-in 0.45s ease;
}

.auth-card--wide {
  max-width: 460px;
}

@keyframes auth-card-in {
  from {
    transform: translateY(10px);
  }
  to {
    transform: translateY(0);
  }
}

.auth-mobile-brand {
  display: none;
}

.auth-mobile-name {
  color: var(--el-text-color-primary);
  font-size: 20px;
  font-weight: 700;
  letter-spacing: 0.3px;
}

.auth-mobile-y {
  color: var(--el-color-primary);
}

@media (max-width: 1024px) {
  .auth-page {
    grid-template-columns: 1fr;
  }

  .auth-brand-panel {
    display: none;
  }

  .auth-main {
    min-height: 100vh;
    padding: 40px 24px;
  }

  .auth-mobile-brand {
    display: flex;
    align-items: center;
    gap: 10px;
    margin-bottom: 26px;
  }

  .auth-mobile-brand img {
    display: block;
    width: 32px;
    height: 32px;
    border-radius: 4px;
  }
}

@media (max-width: 480px) {
  .auth-main {
    align-items: flex-start;
    padding: 20px 14px;
  }

  .auth-card {
    max-width: none;
    margin: 0 auto;
    padding: 28px 22px 22px;
    border-radius: 6px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .auth-card {
    animation: none;
  }
}
</style>
