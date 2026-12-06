import { ElMessage, ElMessageBox } from 'element-plus';

const toMessageType = (variant?: string): 'success' | 'warning' | 'info' | 'error' => {
  switch (variant) {
    case 'success':
      return 'success';
    case 'warning':
      return 'warning';
    case 'danger':
    case 'error':
      return 'error';
    default:
      return 'info';
  }
};

export const useAlertService = () => new AlertService();

export default class AlertService {
  showInfo(toastMessage: string, toastOptions?: any) {
    this.show(toastMessage, { variant: 'info', ...toastOptions });
  }

  showSuccess(toastMessage: string) {
    this.show(toastMessage, { variant: 'success' });
  }

  showWarning(toastMessage: string) {
    this.show(toastMessage, { variant: 'warning' });
  }

  showError(toastMessage: string) {
    this.show(toastMessage, { variant: 'danger' });
  }

  /**
   * 以弹窗展示需要用户仔细阅读的错误详情（例如连接测试失败原因）。
   */
  showErrorDetail(title: string, message: string) {
    return ElMessageBox.alert(message, title, {
      type: 'error',
      confirmButtonText: '知道了',
      closeOnClickModal: false,
    }).catch(() => undefined);
  }

  private show(message: string, options: { variant?: string; [key: string]: any }) {
    const { variant, autoHideDelay } = options;
    ElMessage({
      message,
      type: toMessageType(variant),
      duration: autoHideDelay ?? 5000,
      showClose: true,
    });
  }

  showHttpError(httpErrorResponse: any) {
    let errorMessage: string | null = null;
    switch (httpErrorResponse.status) {
      case 0:
        errorMessage = '服务器无法访问';
        break;

      case 400: {
        const arr = Object.keys(httpErrorResponse.headers ?? {});
        for (const entry of arr) {
          if (entry.toLowerCase().endsWith('app-error')) {
            errorMessage = httpErrorResponse.headers[entry];
          }
        }
        if (!errorMessage) {
          errorMessage = httpErrorResponse.data?.errorMessage;
        }
        if (!errorMessage) {
          errorMessage = httpErrorResponse.data?.detail;
        }
        if (!errorMessage && httpErrorResponse.data?.fieldErrors) {
          errorMessage = 'Validation error';
        } else if (!errorMessage) {
          errorMessage = httpErrorResponse.data?.message;
        }
        break;
      }

      case 404: {
        // 优先展示后端返回的具体原因（例如任务实例不存在），避免把接口 404 误报为「页面不存在」。
        const arr = Object.keys(httpErrorResponse.headers ?? {});
        for (const entry of arr) {
          if (entry.toLowerCase().endsWith('app-error')) {
            errorMessage = httpErrorResponse.headers[entry];
          }
        }
        if (!errorMessage) {
          errorMessage = httpErrorResponse.data?.detail || httpErrorResponse.data?.message;
        }
        if (!errorMessage) {
          errorMessage = '请求的资源不存在.';
        }
        break;
      }

      default:
        errorMessage = httpErrorResponse.data?.message;
    }
    if (!errorMessage) {
      errorMessage = '请求失败';
    }
    this.showError(errorMessage);
  }
}
