import { EditorState, type Extension } from '@codemirror/state';
import { EditorView, highlightActiveLine, highlightActiveLineGutter, lineNumbers } from '@codemirror/view';
import { history } from '@codemirror/commands';
import {
  bracketMatching,
  codeFolding,
  defaultHighlightStyle,
  foldGutter,
  indentOnInput,
  indentUnit,
  syntaxHighlighting,
} from '@codemirror/language';

/**
 * 统一的 SQL 编辑器浅色主题，和 Element Plus 表单风格保持一致。
 */
export const sqlEditorLightTheme: Extension = [
  EditorView.theme(
    {
      '&': {
        color: '#0f172a',
        backgroundColor: '#ffffff',
        fontSize: '13px',
      },
      '.cm-content': {
        caretColor: '#2563eb',
        fontFamily: "'Menlo', 'Monaco', 'Courier New', monospace",
      },
      '.cm-cursor, .cm-dropCursor': {
        borderLeftColor: '#2563eb',
      },
      '.cm-content::selection': {
        backgroundColor: '#bfd6fe',
        color: '#0f172a',
      },
      '.cm-content ::selection': {
        backgroundColor: '#bfd6fe',
        color: '#0f172a',
      },
      '.cm-gutters': {
        backgroundColor: '#f8fafc',
        color: '#94a3b8',
        border: 'none',
        borderRight: '1px solid #e6ebf3',
      },
      '.cm-activeLine': {
        backgroundColor: '#f8fafc',
      },
      '.cm-activeLineGutter': {
        backgroundColor: '#eef2f7',
        color: '#475569',
      },
      '.cm-foldPlaceholder': {
        backgroundColor: '#eef2f7',
        border: '1px solid #e6ebf3',
        color: '#64748b',
      },
      '.cm-scroller': {
        fontFamily: "'Menlo', 'Monaco', 'Courier New', monospace",
        lineHeight: '1.5',
      },
      '.cm-tooltip': {
        border: '1px solid #e6ebf3',
        backgroundColor: '#ffffff',
      },
    },
    { dark: false },
  ),
  syntaxHighlighting(defaultHighlightStyle, { fallback: true }),
];

/**
 * SQL 编辑器通用扩展：行号、当前行、历史、自动缩进、括号匹配、代码折叠、自动换行和浅色主题。
 *
 * <p>调用方只需再追加语言、快捷键、补全和自定义监听扩展。</p>
 */
export function sqlEditorBaseExtensions(): Extension[] {
  return [
    lineNumbers(),
    highlightActiveLine(),
    highlightActiveLineGutter(),
    history(),
    indentOnInput(),
    indentUnit.of('  '),
    EditorState.tabSize.of(2),
    bracketMatching(),
    codeFolding(),
    foldGutter(),
    EditorView.lineWrapping,
    sqlEditorLightTheme,
  ];
}
