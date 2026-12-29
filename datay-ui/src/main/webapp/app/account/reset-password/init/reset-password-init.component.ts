import { type Ref, defineComponent, ref } from 'vue';
import { useVuelidate } from '@vuelidate/core';
import { email, maxLength, minLength, required } from '@vuelidate/validators';
import axios from 'axios';
import AuthLayout from '@/account/auth/AuthLayout.vue';

const validations = {
  resetAccount: {
    email: {
      required,
      minLength: minLength(5),
      maxLength: maxLength(254),
      email,
    },
  },
};

interface ResetAccount {
  email: string | null;
}

export default defineComponent({
  name: 'ResetPasswordInit',
  components: {
    AuthLayout,
  },
  validations,
  setup() {
    const error: Ref<string | null> = ref(null);
    const success: Ref<boolean> = ref(false);
    const isSubmitting: Ref<boolean> = ref(false);
    const resetAccount: Ref<ResetAccount> = ref({
      email: null,
    });

    return {
      error,
      success,
      isSubmitting,
      resetAccount,
      v$: useVuelidate(),
    };
  },
  methods: {
    async requestReset(): Promise<void> {
      this.error = null;
      this.isSubmitting = true;
      try {
        await axios.post('api/account/reset-password/init', (this.resetAccount.email || '').trim(), {
          headers: {
            'content-type': 'text/plain',
          },
        });
        this.success = true;
      } catch {
        this.success = false;
        this.error = 'ERROR';
      } finally {
        this.isSubmitting = false;
      }
    },
  },
});
