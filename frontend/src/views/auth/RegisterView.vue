<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'

import { useAuthStore } from '@/stores/auth'
import { BusinessError } from '@/api/http'
import BrandMark from '@/components/BrandMark.vue'
import {
  USERNAME_RULE,
  USERNAME_LENGTH_RULE,
  PASSWORD_RULE,
  PASSWORD_LENGTH_RULE,
  PHONE_RULE,
  NICKNAME_RULE,
  confirmPasswordRule,
} from '@/utils/validation'

/**
 * 注册页
 *
 * 与后端 RegisterRequest 的对应关系：
 *   username  必填 3–32
 *   phone     选填，格式校验
 *   password  必填 6–32
 *   nickname  选填 ≤64
 *
 * confirmPassword 是纯前端的字段，不发给后端 —— 契约里没有它。
 */

const auth = useAuthStore()
const router = useRouter()

const formRef = ref<FormInstance>()
const submitting = ref(false)
const formError = ref('')

const form = ref({
  username: '',
  phone: '',
  password: '',
  confirmPassword: '',
  nickname: '',
})

const rules: FormRules = {
  username: [USERNAME_RULE, USERNAME_LENGTH_RULE],
  // 选填字段：required 不设，pattern 只在有输入时校验
  phone: [PHONE_RULE],
  password: [PASSWORD_RULE, PASSWORD_LENGTH_RULE],
  confirmPassword: confirmPasswordRule(() => form.value.password),
  nickname: [NICKNAME_RULE],
}

async function handleSubmit(): Promise<void> {
  formError.value = ''

  if (!formRef.value) return
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return

  submitting.value = true
  try {
    await auth.register({
      username: form.value.username.trim(),
      // 空字符串要转成 undefined：后端 @Pattern 对 "" 会判定为格式不合法，
      // 而语义上"没填手机号"应该是缺省，不是填了空值
      phone: form.value.phone.trim() || undefined,
      password: form.value.password,
      nickname: form.value.nickname.trim() || undefined,
    })

    ElMessage.success('注册成功，请登录')
    // 带上用户名跳转，省去用户重输
    await router.replace({
      name: 'login',
      query: { username: form.value.username.trim() },
    })
  } catch (error) {
    formError.value =
      error instanceof BusinessError
        ? error.message
        : '注册失败了，请稍后重试。'
  } finally {
    submitting.value = false
  }
}

function goLogin(): void {
  void router.push({ name: 'login' })
}
</script>

<template>
  <main class="auth">
    <section class="auth__aside">
      <div class="auth__brand">
        <BrandMark :size="34" />
      </div>

      <div class="auth__pitch">
        <h1 class="auth__slogan">
          从<span class="cm-mark cm-mark-in">第一条笔记</span><br />开始积累
        </h1>
        <p class="auth__desc">
          这里不看你已经会多少，只看你今天比昨天多懂了什么。
        </p>
      </div>
    </section>

    <section class="auth__panel">
      <div class="auth__form-wrap">
        <header class="auth__head">
          <h2 class="auth__title">创建账号</h2>
          <p class="cm-meta">
            已经有账号了？<a href="#" @click.prevent="goLogin">去登录</a>
          </p>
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
              placeholder="3–32 个字符，登录时使用"
              autocomplete="username"
              clearable
            />
          </ElFormItem>

          <ElFormItem label="手机号" prop="phone">
            <ElInput
              v-model="form.phone"
              placeholder="选填"
              autocomplete="tel"
              maxlength="11"
              clearable
            />
          </ElFormItem>

          <ElFormItem label="密码" prop="password">
            <ElInput
              v-model="form.password"
              type="password"
              placeholder="6–32 个字符"
              autocomplete="new-password"
              show-password
            />
          </ElFormItem>

          <ElFormItem label="确认密码" prop="confirmPassword">
            <ElInput
              v-model="form.confirmPassword"
              type="password"
              placeholder="再输入一次"
              autocomplete="new-password"
              show-password
            />
          </ElFormItem>

          <ElFormItem label="昵称" prop="nickname">
            <ElInput
              v-model="form.nickname"
              placeholder="选填，不填就用用户名"
              maxlength="64"
              clearable
            />
          </ElFormItem>

          <ElButton
            class="auth__submit"
            type="primary"
            size="large"
            :loading="submitting"
            native-type="submit"
          >
            {{ submitting ? '正在创建' : '创建账号' }}
          </ElButton>
        </ElForm>

        <p class="auth__foot cm-meta">
          密码使用 BCrypt 加密存储。请不要使用你在其他网站用过的密码。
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

.auth__aside {
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: var(--cm-space-7);
  padding: var(--cm-space-8) clamp(40px, 7vw, 96px);
  border-right: 1px solid var(--cm-line);
  background: var(--cm-surface);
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
  max-width: 32ch;
  color: var(--cm-ink-3);
  line-height: var(--cm-leading-body);
}

/* 入场编排：品牌语先落位，表单紧随其后 —— 全页一次，不做分散特效 */
.auth__pitch {
  animation: auth-rise 0.55s 0.05s ease backwards;
}

.auth__form-wrap {
  animation: auth-rise 0.55s 0.15s ease backwards;
}

@keyframes auth-rise {
  from {
    opacity: 0;
    transform: translateY(14px);
  }
  to {
    opacity: 1;
    transform: none;
  }
}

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
  margin-bottom: var(--cm-space-5);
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
  margin-top: var(--cm-space-5);
  padding-top: var(--cm-space-4);
  border-top: 1px solid var(--cm-line-soft);
  max-width: 40ch;
}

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
