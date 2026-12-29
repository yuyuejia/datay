import { shallowMount } from '@vue/test-utils';
import axios from 'axios';
import sinon from 'sinon';
import ResetPasswordInit from './reset-password-init.vue';

type ResetPasswordInitComponentType = InstanceType<typeof ResetPasswordInit>;

const axiosStub = {
  get: sinon.stub(axios, 'get'),
  post: sinon.stub(axios, 'post'),
};

describe('Reset Component Init', () => {
  let resetPasswordInit: ResetPasswordInitComponentType;

  beforeEach(() => {
    axiosStub.post.reset();
    const wrapper = shallowMount(ResetPasswordInit, {
      global: {
        stubs: {
          'router-link': true,
        },
      },
    });
    resetPasswordInit = wrapper.vm;
  });

  it('should reset request be a success', async () => {
    // Given
    resetPasswordInit.resetAccount.email = 'test@example.com';
    axiosStub.post.resolves();

    // When
    await resetPasswordInit.requestReset();

    // Then
    expect(
      axiosStub.post.calledWith('api/account/reset-password/init', 'test@example.com', {
        headers: {
          'content-type': 'text/plain',
        },
      }),
    ).toBeTruthy();
    expect(resetPasswordInit.success).toBeTruthy();
    expect(resetPasswordInit.error).toBeNull();
    expect(resetPasswordInit.isSubmitting).toBe(false);
  });

  it('should reset request fail as an error', async () => {
    // Given
    resetPasswordInit.resetAccount.email = 'test@example.com';
    axiosStub.post.rejects({
      response: {
        status: null,
        data: {
          type: null,
        },
      },
    });

    // When
    await resetPasswordInit.requestReset();
    await resetPasswordInit.$nextTick();

    // Then
    expect(resetPasswordInit.success).toBe(false);
    expect(resetPasswordInit.error).toEqual('ERROR');
    expect(resetPasswordInit.isSubmitting).toBe(false);
  });
});
