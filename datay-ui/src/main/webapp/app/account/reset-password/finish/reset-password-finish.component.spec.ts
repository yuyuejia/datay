import axios from 'axios';
import sinon from 'sinon';
import { shallowMount } from '@vue/test-utils';
import ResetPasswordFinish from './reset-password-finish.vue';

type ResetPasswordFinishComponentType = InstanceType<typeof ResetPasswordFinish>;

const axiosStub = {
  get: sinon.stub(axios, 'get'),
  post: sinon.stub(axios, 'post'),
};

const mountResetPasswordFinish = (query: Record<string, string> = {}) =>
  shallowMount(ResetPasswordFinish, {
    global: {
      stubs: {
        'router-link': true,
      },
      mocks: {
        $route: { query },
      },
    },
  });

describe('Reset Component Finish', () => {
  let resetPasswordFinish: ResetPasswordFinishComponentType;

  beforeEach(() => {
    axiosStub.post.reset();
    const wrapper = mountResetPasswordFinish({ key: 'reset-key' });
    resetPasswordFinish = wrapper.vm;
  });

  it('should read the reset key from the route query', () => {
    expect(resetPasswordFinish.key).toBe('reset-key');
    expect(resetPasswordFinish.keyMissing).toBe(false);
  });

  it('should mark the request as invalid when the reset key is missing', () => {
    const wrapper = mountResetPasswordFinish();
    expect(wrapper.vm.keyMissing).toBe(true);
  });

  it('should reset finish be a success', async () => {
    // Given
    resetPasswordFinish.resetAccount.newPassword = 'new-password';
    axiosStub.post.resolves();

    // When
    await resetPasswordFinish.finishReset();

    // Then
    expect(
      axiosStub.post.calledWith('api/account/reset-password/finish', {
        key: 'reset-key',
        newPassword: 'new-password',
      }),
    ).toBeTruthy();
    expect(resetPasswordFinish.success).toBeTruthy();
    expect(resetPasswordFinish.error).toBeNull();
    expect(resetPasswordFinish.isSubmitting).toBe(false);
  });

  it('should reset request fail as an error', async () => {
    // Given
    resetPasswordFinish.resetAccount.newPassword = 'new-password';
    axiosStub.post.rejects({
      response: {
        status: null,
        data: {
          type: null,
        },
      },
    });

    // When
    await resetPasswordFinish.finishReset();
    await resetPasswordFinish.$nextTick();

    // Then
    expect(resetPasswordFinish.success).toBeNull();
    expect(resetPasswordFinish.error).toEqual('ERROR');
    expect(resetPasswordFinish.isSubmitting).toBe(false);
  });
});
