import { defineComponent } from 'vue';

import AuthLayout from '@/account/auth/AuthLayout.vue';
import LoginForm from '@/account/login-form/login-form.vue';

export default defineComponent({
  name: 'Login',
  components: {
    AuthLayout,
    'login-form': LoginForm,
  },
  setup() {
    return {
      year: new Date().getFullYear(),
    };
  },
});
