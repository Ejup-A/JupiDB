'use client';

import React, { useEffect, useRef } from 'react';
import { EditorState } from '@codemirror/state';
import { EditorView, keymap, lineNumbers, highlightActiveLine } from '@codemirror/view';
import { defaultKeymap, history, historyKeymap } from '@codemirror/commands';
import { sql, PostgreSQL } from '@codemirror/lang-sql';
import { HighlightStyle, syntaxHighlighting } from '@codemirror/language';
import { autocompletion } from '@codemirror/autocomplete';
import { tags } from '@lezer/highlight';

const jupiHighlight = HighlightStyle.define([
  { tag: tags.keyword, color: '#F59E0B', fontWeight: '600' },
  { tag: tags.string, color: '#34D399' },
  { tag: tags.number, color: '#60A5FA' },
  { tag: tags.comment, color: '#64748B', fontStyle: 'italic' },
  { tag: tags.operator, color: '#E2E8F0' },
  { tag: tags.typeName, color: '#C084FC' },
  { tag: tags.function(tags.variableName), color: '#38BDF8' },
]);

const jupiTheme = EditorView.theme(
  {
    '&': {
      backgroundColor: '#0B0D10',
      color: '#E2E8F0',
      fontSize: '13px',
      fontFamily: 'var(--font-mono), monospace',
      height: '100%',
    },
    '.cm-content': {
      padding: '12px 0',
      caretColor: '#F59E0B',
    },
    '.cm-gutters': {
      backgroundColor: '#0E1116',
      color: '#64748B',
      borderRight: '1px solid rgba(148, 163, 184, 0.12)',
    },
    '.cm-activeLineGutter': {
      backgroundColor: '#161B22',
      color: '#E2E8F0',
    },
    '.cm-activeLine': {
      backgroundColor: 'rgba(148, 163, 184, 0.06)',
    },
    '.cm-selectionBackground, ::selection': {
      backgroundColor: 'rgba(245, 158, 11, 0.25) !important',
    },
    '&.cm-focused': {
      outline: 'none',
    },
    '.cm-tooltip.cm-tooltip-autocomplete': {
      backgroundColor: '#12151B',
      border: '1px solid #334155',
      borderRadius: '8px',
      color: '#E2E8F0',
    },
  },
  { dark: true },
);

interface SqlCodeEditorProps {
  value: string;
  onChange: (next: string) => void;
  onExecuteShortcut?: () => void;
  schemaMap?: Record<string, string[]>;
}

export function SqlCodeEditor({
  value,
  onChange,
  onExecuteShortcut,
  schemaMap = {},
}: SqlCodeEditorProps) {
  const hostRef = useRef<HTMLDivElement | null>(null);
  const viewRef = useRef<EditorView | null>(null);
  const onChangeRef = useRef(onChange);
  const onRunRef = useRef(onExecuteShortcut);

  useEffect(() => {
    onChangeRef.current = onChange;
    onRunRef.current = onExecuteShortcut;
  }, [onChange, onExecuteShortcut]);

  useEffect(() => {
    const el = hostRef.current;
    if (!el) return;

    const runShortcut = keymap.of([
      {
        key: 'Mod-Enter',
        run: () => {
          onRunRef.current?.();
          return true;
        },
      },
      {
        key: 'Ctrl-Enter',
        run: () => {
          onRunRef.current?.();
          return true;
        },
      },
    ]);

    const state = EditorState.create({
      doc: value,
      extensions: [
        lineNumbers(),
        highlightActiveLine(),
        history(),
        runShortcut,
        keymap.of([...defaultKeymap, ...historyKeymap]),
        sql({ dialect: PostgreSQL, schema: schemaMap }),
        autocompletion(),
        syntaxHighlighting(jupiHighlight),
        jupiTheme,
        EditorView.updateListener.of((update) => {
          if (update.docChanged) {
            onChangeRef.current(update.state.doc.toString());
          }
        }),
      ],
    });

    const view = new EditorView({ state, parent: el });
    viewRef.current = view;

    return () => {
      view.destroy();
      viewRef.current = null;
    };
    // Rebuild editor when schemaMap changes cleanly without losing focus unnecessarily
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [JSON.stringify(schemaMap)]);

  useEffect(() => {
    const view = viewRef.current;
    if (!view) return;
    const current = view.state.doc.toString();
    if (current !== value) {
      view.dispatch({
        changes: { from: 0, to: current.length, insert: value },
      });
    }
  }, [value]);

  return (
    <div
      ref={hostRef}
      data-testid="sql-codemirror-editor"
      className="h-56 w-full overflow-auto rounded-lg border border-slate-800 bg-[#0B0D10]"
    />
  );
}
