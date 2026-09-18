<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import type { FormInstance, FormRules } from 'element-plus'

import { useAuthStore } from '@/stores/auth'
import { BusinessError } from '@/api/http'
import BrandMark from '@/components/BrandMark.vue'
import { USERNAME_RULE, PASSWORD_RULE } from '@/utils/validation'
import { ElMessage } from 'element-plus'

/**
 * 登录页
 * ------------------------------------------------------------
 * 这是全站第一个端到端落地的页面，因此它同时是「视觉样板」和
 * 「工程规范样板」：表单校验、错误处理、loading、跳转回原目标、
 * 键盘可用性都在这里定下标准。
 */

const auth = useAuthStore()
const router = useRouter()
const route = useRoute()

const formRef = ref<FormInstance>()
const submitting = ref(false)
/** 表单级错误文案：承载后端返回的失败原因（如"用户名或密码不正确"） */
const formError = ref('')

const form = ref({
  username: '',
  password: '',
})

const rules: FormRules = {
  username: USERNAME_RULE,
  password: PASSWORD_RULE,
}

onMounted(() => {
  // 从注册页跳回来时带上刚注册的用户名，省去用户重输
  const preset = route.query.username
  if (typeof preset === 'string' && preset) {
    form.value.username = preset
  }
})

async function handleSubmit(): Promise<void> {
  formError.value = ''

  // validate 返回 false 时 Element 已在字段下显示具体原因，这里不重复提示
  if (!formRef.value) return
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return

  submitting.value = true
  try {
    await auth.login({
      username: form.value.username.trim(),
      password: form.value.password,
    })

    ElMessage.success('登录成功')

    // 跳回被拦截前的目标页；没有则进首页。
    // 只接受站内路径（单个 / 开头，拒绝 //host 这种协议相对地址）：
    // redirect 来自 URL 查询参数，任何人都能构造 /login?redirect=... 链接，
    // 不校验就是一个开放重定向入口
    const redirect = route.query.redirect
    const target =
      typeof redirect === 'string' && /^\/(?!\/)/.test(redirect) ? redirect : '/'
    await router.replace(target)
  } catch (error) {
    formError.value =
      error instanceof BusinessError
        ? error.message
        : '登录失败了，请稍后重试。'
  } finally {
    submitting.value = false
  }
}

function goRegister(): void {
  void router.push({ name: 'register' })
}
</script>

<template>
  <main class="auth">
    <!-- 左栏：品牌与主张 -->
    <section class="auth__aside">
      <div class="auth__brand">
        <BrandMark :size="34" />
      </div>

      <div class="auth__pitch">
        <h1 class="auth__slogan">记录技术成长<br />分享代码瞬间</h1>
        <p class="auth__desc">
          面向在校学生与入门开发者的轻量技术社区。
          不用等流量眷顾，你写的每一条都会被同路人看到。
        </p>
      </div>

      <ul class="auth__points">
        <li>
          <span class="auth__point-key">图文笔记</span>
          <span>一个知识点、一次踩坑，随手记下来</span>
        </li>
        <li>
          <span class="auth__point-key">短视频</span>
          <span>十分钟讲清一个 bug 是怎么解决的</span>
        </li>
        <li>
          <span class="auth__point-key">实时弹幕</span>
          <span>看着教程就能问出口，不用等回复</span>
        </li>
      </ul>
    </section>

    <!-- 右栏：表单 -->
    <section class="auth__panel">
      <div class="auth__form-wrap">
        <header class="auth__head">
          <h2 class="auth__title">登录码刻</h2>
          <p class="cm-meta">还没有账号？<a href="#" @click.prevent="goRegister">立即注册</a></p>
        </header>

        <ElAlert
          v-if="formError"
          class="auth__alert"
          :title="formError"
          type="error"
          :closable="false"
          show-icon
        />

        <ElForm
          ref="formRef"
          :model="form"
          :rules="rules"
          label-position="top"
          size="large"
          :disabled="submitting"
          @submit.prevent="handleSubmit"
        >
          <ElFormItem label="用户名" prop="username">
            <ElInput
              v-model="form.username"
              placeholder="请输入用户名"
              autocomplete="username"
              :prefix-icon="undefined"
              clearable
            />
          </ElFormItem>

          <ElFormItem label="密码" prop="password">
            <ElInput
              v-model="form.password"
              type="password"
              placeholder="请输入密码"
              autocomplete="current-password"
              show-password
              @keyup.enter="handleSubmit"
            />
          </ElFormItem>

          <ElButton
            class="auth__submit"
            type="primary"
            size="large"
            :loading="submitting"
            native-type="submit"
          >
            {{ submitting ? '正在登录' : '登录' }}
          </ElButton>
        </ElForm>

        <p class="auth__foot cm-meta">
          登录即表示你同意本项目的使用约定。这是个人学习项目，请勿填写真实敏感信息。
        </p>
      </div>
    </section>
  </main>
</template>

<style scoped>
.auth {
  min-height: 100vh;
  display: grid;
  grid-template-columns: 1.15fr 1fr;
}

/* ---------- 左栏：品牌 ---------- */
.auth__aside {
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: var(--cm-space-7);
  padding: var(--cm-space-8) clamp(40px, 7vw, 96px);
  border-right: 1px solid var(--cm-line);
  background: var(--cm-surface);
}

.auth__brand {
  display: flex;
  align-items: center;
}

.auth__slogan {
  font-size: clamp(28px, 3.2vw, 40px);
  line-height: 1.25;
  letter-spacing: -0.02em;
  font-weight: var(--cm-weight-semibold);
  max-width: 14ch;
}

.auth__desc {
  margin-top: var(--cm-space-4);
  max-width: 34ch;
  color: var(--cm-ink-3);
  line-height: var(--cm-leading-body);
}

.auth__points {
  display: flex;
  flex-direction: column;
  gap: var(--cm-space-3);
  max-width: 38ch;
}

.auth__points li {
  display: grid;
  grid-template-columns: 76px 1fr;
  align-items: baseline;
  gap: var(--cm-space-3);
  padding-top: var(--cm-space-3);
  border-top: 1px solid var(--cm-line-soft);
  font-size: var(--cm-text-meta);
  color: var(--cm-ink-3);
}

/* 等宽字体承担「技术」声部，而不是用彩色标签堆砌 */
.auth__point-key {
  font-family: var(--cm-font-code);
  font-size: var(--cm-text-meta);
  color: var(--cm-accent);
}

/* ---------- 右栏：表单 ---------- */
.auth__panel {
  display: flex;
  align-items: center;
  justify-content: center;
  padding: var(--cm-space-8) var(--cm-space-6);
}

.auth__form-wrap {
  width: 100%;
  max-width: 372px;
}

.auth__head {
  margin-bottom: var(--cm-space-6);
}

.auth__title {
  font-size: var(--cm-text-title);
  margin-bottom: var(--cm-space-2);
}

.auth__alert {
  margin-bottom: var(--cm-space-5);
}

.auth__submit {
  width: 100%;
  margin-top: var(--cm-space-2);
}

.auth__foot {
  margin-top: var(--cm-space-6);
  padding-top: var(--cm-space-4);
  border-top: 1px solid var(--cm-line-soft);
  max-width: 40ch;
}

/* ---------- 窄屏：隐藏品牌栏，表单占满 ----------
   移动端优先保证「能顺畅完成登录」这一件事 */
@media (max-width: 900px) {
  .auth {
    grid-template-columns: 1fr;
  }

  .auth__aside {
    display: none;
  }

  .auth__panel {
    padding: var(--cm-space-6) var(--cm-space-4);
    align-items: flex-start;
  }

  .auth__form-wrap {
    max-width: 420px;
    margin: 0 auto;
  }
}
</style>
