import { vitest } from 'vitest';
import { ElMessage, ElMessageBox } from 'element-plus';
import AlertService from './alert.service';

vitest.mock('element-plus', () => ({
  ElMessage: vitest.fn(),
  ElMessageBox: {
    alert: vitest.fn().mockResolvedValue('confirm'),
  },
}));

describe('Alert Service test suite', () => {
  let alertService: AlertService;

  beforeEach(() => {
    vitest.clearAllMocks();
    alertService = new AlertService();
  });

  it('should show error message', () => {
    alertService.showError('translatedMessage');

    expect(ElMessage).toHaveBeenCalledTimes(1);
    expect(ElMessage).toHaveBeenCalledWith(
      expect.objectContaining({
        message: 'translatedMessage',
        type: 'error',
      }),
    );
  });

  it('should show detailed error in a dialog', () => {
    alertService.showErrorDetail('连接测试失败', '连接测试失败：Connection refused（请检查端口是否开放）');

    expect(ElMessageBox.alert).toHaveBeenCalledWith(
      '连接测试失败：Connection refused（请检查端口是否开放）',
      '连接测试失败',
      expect.objectContaining({ type: 'error' }),
    );
  });

  it('should show not reachable message when http status = 0', () => {
    alertService.showHttpError({ status: 0 });

    expect(ElMessage).toHaveBeenCalledTimes(1);
    expect(ElMessage).toHaveBeenCalledWith(
      expect.objectContaining({
        message: '服务器无法访问',
        type: 'error',
      }),
    );
  });

  it('should show parameterized error message when http status = 400 and entity headers', () => {
    alertService.showHttpError({
      status: 400,
      headers: {
        'x-jhipsterapp-error': 'Updation Error',
        'x-jhipsterapp-params': 'dummyEntity',
      },
    });

    expect(ElMessage).toHaveBeenCalledWith(
      expect.objectContaining({
        message: 'Updation Error',
        type: 'error',
      }),
    );
  });

  it('should show business error message when http status = 400 and errorMessage', () => {
    alertService.showHttpError({
      status: 400,
      data: {
        message: 'error.datasetInUse',
        errorMessage: '数据集正被 1 个看板引用',
      },
    });

    expect(ElMessage).toHaveBeenCalledTimes(1);
    expect(ElMessage).toHaveBeenCalledWith(
      expect.objectContaining({
        message: '数据集正被 1 个看板引用',
        type: 'error',
      }),
    );
  });

  it('should show problem detail when http status = 400 and detail', () => {
    alertService.showHttpError({
      status: 400,
      data: {
        title: 'Bad Request',
        detail: '任务编排存在循环嵌套: A -> B -> A',
      },
    });

    expect(ElMessage).toHaveBeenCalledTimes(1);
    expect(ElMessage).toHaveBeenCalledWith(
      expect.objectContaining({
        message: '任务编排存在循环嵌套: A -> B -> A',
        type: 'error',
      }),
    );
  });

  it('should show validation error message when http status = 400 and fieldErrors', () => {
    alertService.showHttpError({
      status: 400,
      headers: {
        'x-jhipsterapp-error400': 'error',
        'x-jhipsterapp-params400': 'dummyEntity',
      },
      data: {
        message: 'Validation error',
        fieldErrors: {
          field1: 'error1',
        },
      },
    });

    expect(ElMessage).toHaveBeenCalledTimes(1);
    expect(ElMessage).toHaveBeenCalledWith(
      expect.objectContaining({
        message: 'Validation error',
        type: 'error',
      }),
    );
  });

  it('should show error message when http status = 404', () => {
    alertService.showHttpError({ status: 404 });

    expect(ElMessage).toHaveBeenCalledTimes(1);
    expect(ElMessage).toHaveBeenCalledWith(
      expect.objectContaining({
        message: '请求的资源不存在.',
        type: 'error',
      }),
    );
  });

  it('should prefer the server message when http status = 404', () => {
    alertService.showHttpError({ status: 404, data: { message: '任务实例不存在或已被删除' } });

    expect(ElMessage).toHaveBeenCalledTimes(1);
    expect(ElMessage).toHaveBeenCalledWith(
      expect.objectContaining({
        message: '任务实例不存在或已被删除',
        type: 'error',
      }),
    );
  });

  it('should show error message when http status != 400,404', () => {
    alertService.showHttpError({ status: 500, data: { message: 'Error 500' } });

    expect(ElMessage).toHaveBeenCalledTimes(1);
    expect(ElMessage).toHaveBeenCalledWith(
      expect.objectContaining({
        message: 'Error 500',
        type: 'error',
      }),
    );
  });
});
