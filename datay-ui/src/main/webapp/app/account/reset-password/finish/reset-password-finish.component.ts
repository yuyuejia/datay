import { type Ref, defineComponent, ref } from 'vue';
import axios from 'axios';
import { useVuelidate } from '@vuelidate/core';
import { maxLength, minLength, required, sameAs } from '@vuelidate/validators';
import AuthLayout from '@/account/auth/AuthLayout.vue';

export default defineComponent({
  name: 'ResetPasswordFinish',
  components: {
    AuthLayout,
  },
  validations() {
    return {
      resetAccount: {
        newPassword: {
          required,
          minLength: minLength(4),
          maxLength: maxLength(50),
        },
        confirmPassword: {
          required,
          minLength: minLength(4),
          maxLength: maxLength(50),
          sameAsPassword: sameAs(this.resetAccount.newPassword),
        },
      },
    };
  },
  setup() {
    const success: Ref<string | null> = ref(null);
    const error: Ref<string | null> = ref(null);
    const keyMissing: Ref<boolean> = ref(false);
    const key: Ref<any> = ref(null);
    const isSubmitting: Ref<boolean> = ref(false);
    const resetAccount: Ref<any> = ref({
      newPassword: null,
      confirmPassword: null,
    });

    return {
      success,
      error,
      keyMissing,
      key,
      isSubmitting,
      resetAccount,
      v$: useVuelidate(),
    };
  },
  created(): void {
    const queryKey = this.$route?.query?.key;
    this.key = Array.isArray(queryKey) ? queryKey[0] : queryKey;
    this.keyMissing = !this.key;
  },
  methods: {
    async finishReset(): Promise<void> {
      this.error = null;
      this.success = null;
      this.isSubmitting = true;
      try {
        await axios.post('api/account/reset-password/finish', { key: this.key, newPassword: this.resetAccount.newPassword });
        this.success = 'OK';
      } catch {
        this.success = null;
        this.error = 'ERROR';
      } finally {
        this.isSubmitting = false;
      }
    },
  },
});
