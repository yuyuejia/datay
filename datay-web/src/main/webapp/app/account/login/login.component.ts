import { defineComponent } from 'vue';

import LoginForm from '@/account/login-form/login-form.vue';

export default defineComponent({
  name: 'Login',
  components: {
    'login-form': LoginForm,
  },
  setup() {
    return {
      logoUrl: '/content/images/logo.svg',
      year: new Date().getFullYear(),
    };
  },
});
