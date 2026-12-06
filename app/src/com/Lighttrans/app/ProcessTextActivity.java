package com.Lighttrans.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.text.Layout;
import android.util.DisplayMetrics;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * “悬浮窗”本体。
 *
 * 它由系统的文本选择菜单（android.intent.action.PROCESS_TEXT）以半透明对话框的形式启动，
 * 因此天然叠加在被选中文本的 App 之上 —— 看起来像悬浮窗，但完全不需要悬浮窗权限。
 *
 * v3.2：译文流式显示（打字机）；可切换翻译风格；可快捷调整模型思考模式。
 */
public class ProcessTextActivity extends Activity {

    /** 超过这个字数就提示“可能超出模型上限”（只提示，不擅自截断）。 */
    private static final int LONG_TEXT_WARN = 20000;

    private EngineStore store;
    private List<Engine> engines;
    private Spinner spEngine, spStyle;
    private TextView tvSrc, tvSrcToggle, tvDst, tvStatus, tvThink;
    private Button btnRetry, btnCopy, btnReplace, btnThink;
    private LinearLayout boxResults;
    private String source = "";
    private String result = "";
    private boolean readOnly = false;
    private boolean srcExpanded = false;
    private boolean longSource = false;
    private int reqSeq = 0;
    private int lastTriggeredPos = -1;
    private int lastStylePos = -1;
    /** 多引擎对比的结构化结果：复制/替换都从这里取，不再去反解 TextView 里的文本。 */
    private List<Result> multiResults;
    /** 当前正在跑的请求，换引擎/关卡片时统一取消。 */
    private final List<TranslateClient.Cancel> running = new ArrayList<TranslateClient.Cancel>();

    /** 单引擎请求的计时器：每 500ms 刷新「已用 x.xs」；onFinish/onDestroy 必须停表。 */
    private boolean elapsedOn = false;
    private long elapsedStart = 0;
    private String elapsedPrefix = "";
    /** 本次请求的「缺 Key」软预检提示（空 = 不需要提示）。 */
    private String keyWarnNote = "";
    private final Runnable elapsedTick = new Runnable() {
        @Override
        public void run() {
            if (!elapsedOn) return;
            long ms = System.currentTimeMillis() - elapsedStart;
            tvStatus.setText(elapsedPrefix + secs(ms) + keyWarnNote);
            tvStatus.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle icicle) {
        super.onCreate(icicle);
        store = new EngineStore(this);

        Window win = getWindow();
        win.setBackgroundDrawable(new ColorDrawable(0x00000000));

        setContentView(R.layout.activity_process_text);
        // 必须在 setContentView 之后：之前调用会被 generateLayout() 重置成 WRAP_CONTENT
        applyWindowWidth(win);

        tvSrc = (TextView) findViewById(R.id.tvSrc);
        tvSrcToggle = (TextView) findViewById(R.id.tvSrcToggle);
        tvDst = (TextView) findViewById(R.id.tvDst);
        tvStatus = (TextView) findViewById(R.id.tvStatus);
        tvThink = (TextView) findViewById(R.id.tvThink);
        boxResults = (LinearLayout) findViewById(R.id.boxResults);
        spEngine = (Spinner) findViewById(R.id.spEngine);
        spStyle = (Spinner) findViewById(R.id.spStyle);
        btnRetry = (Button) findViewById(R.id.btnRetry);
        btnCopy = (Button) findViewById(R.id.btnCopy);
        btnReplace = (Button) findViewById(R.id.btnReplace);
        btnThink = (Button) findViewById(R.id.btnThink);
        Button btnClose = (Button) findViewById(R.id.btnClose);

        Intent it = getIntent();
        CharSequence cs = it == null ? null : it.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT);
        readOnly = it != null && it.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false);
        if (cs == null && it != null) {
            cs = it.getCharSequenceExtra(Intent.EXTRA_TEXT); // 从“分享”菜单进来
            if (cs != null) readOnly = true;                 // 分享进来的文本没法写回原处
        }
        source = cs == null ? "" : cs.toString().trim();
        longSource = source.length() > LONG_TEXT_WARN;

        tvSrc.setText(source);
        // 是否给「展开原文」按实际布局行数判断，而不是字符数：60 字中文换行后可能超过 3 行
        // 却没有入口，90 字符英文可能只占 1 行。post 到布局完成后再量，避免首帧误判。
        tvSrc.post(new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || isDestroyed()) return;
                Layout l = tvSrc.getLayout();
                boolean over;
                if (l != null) {
                    int last = l.getLineCount() - 1;
                    over = last >= 0 && l.getEllipsisCount(last) > 0;
                } else {
                    over = source.length() > 80; // 极端情况下布局还没算出来：退回旧的粗判
                }
                if (!over) return;
                tvSrcToggle.setVisibility(View.VISIBLE);
                tvSrcToggle.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        srcExpanded = !srcExpanded;
                        tvSrc.setMaxLines(srcExpanded ? Integer.MAX_VALUE : 3);
                        tvSrcToggle.setText(srcExpanded ? "收起原文 ▴" : "展开原文 ▾");
                    }
                });
            }
        });
        // 只读入口（分享进入 / 宿主只读选区）的「替换原文」隐藏，并在按钮行原地说明原因
        TextView tvReadOnlyHint = (TextView) findViewById(R.id.tvReadOnlyHint);
        if (readOnly && tvReadOnlyHint != null) tvReadOnlyHint.setVisibility(View.VISIBLE);
        btnReplace.setVisibility(readOnly ? View.GONE : View.VISIBLE);

        // ---------- 引擎下拉 ----------
        engines = store.engines();
        ArrayAdapter<Engine> ad = new ArrayAdapter<Engine>(this, R.layout.item_spinner, engines);
        ad.setDropDownViewResource(R.layout.item_spinner_dropdown);
        spEngine.setAdapter(ad);
        int idx = 0;
        for (int i = 0; i < engines.size(); i++) {
            if (engines.get(i).id.equals(store.selectedId())) {
                idx = i;
                break;
            }
        }
        spEngine.setSelection(idx);
        spEngine.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (pos == lastTriggeredPos) return; // 忽略打开时系统自动触发的那一次
                if (pos >= 0 && pos < engines.size()) store.setSelectedId(engines.get(pos).id);
                updateThinkLabel();
                syncStyleSpinner();
                doTranslate();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        // ---------- 风格下拉（每个引擎各自的翻译风格） ----------
        // 多给一项「自定义」：索引 STYLES.length 是合法的，自定义风格也能如实显示。
        ArrayAdapter<String> sa = new ArrayAdapter<String>(this, R.layout.item_spinner, Prompts.styleLabelsWithCustom());
        sa.setDropDownViewResource(R.layout.item_spinner_dropdown);
        spStyle.setAdapter(sa);
        int styleIdx = styleIndex(engines.isEmpty() ? null : engines.get(idx));
        spStyle.setSelection(styleIdx);
        lastStylePos = styleIdx;
        spStyle.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (pos == lastStylePos) return;
                lastStylePos = pos;
                Engine e = currentEngine();
                if (e == null) return;
                e.style = pos >= 0 && pos < Prompts.STYLES.length
                        ? Prompts.STYLES[pos].id : Prompts.CUSTOM_STYLE_ID;
                store.setEngineStyle(e.id, e.style);
                doTranslate();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        // ---------- 思考模式快捷按钮：自动 → 关闭 → 开启 循环 ----------
        btnThink.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Engine cur = currentEngine();
                if (cur == null) return;
                cur.think = cur.think == Engine.THINK_AUTO ? Engine.THINK_OFF
                        : (cur.think == Engine.THINK_OFF ? Engine.THINK_ON : Engine.THINK_AUTO);
                // 与 EngineStore.setEngineThink 保持一致：切换思考模式就重新探测一次参数支持。
                // 快照里的 thinkParamOk 可能还是上次自动降级后的 false，不一起置回的话，
                // 本次请求根本不会带思考参数，收尾时还会把持久化里刚置回的 true 冲回 false，
                // 结果就是“界面上开关在变，实际请求参数永远不变”。
                cur.thinkParamOk = true;
                store.setEngineThink(cur.id, cur.think);
                updateThinkLabel();
                doTranslate();
            }
        });
        updateThinkLabel();

        btnClose.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        btnRetry.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doTranslate();
            }
        });
        btnCopy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String s = "";
                if (multiResults != null && !multiResults.isEmpty()) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < multiResults.size(); i++) {
                        Result r = multiResults.get(i);
                        if (r.text.length() == 0) continue;
                        sb.append(r.name).append("：\n").append(r.text).append("\n\n");
                    }
                    s = sb.toString().trim();
                } else if (result.length() > 0) {
                    s = result;
                }
                if (s.length() == 0) {
                    // 翻译失败/超时/空结果时以前会静默复制原文：用户会把原文当成译文粘走，
                    // 而且按钮还会显示“已复制”。现在明确提示，不写剪贴板。
                    toast("还没有译文");
                    return;
                }
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("轻译", s));
                btnCopy.setText("已复制");
                btnCopy.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        btnCopy.setText("复制");
                    }
                }, 1200);
            }
        });
        btnReplace.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String out = bestTranslation();
                if (out.length() == 0) {
                    toast("还没有译文");
                    return;
                }
                replaceAndFinish(out);
            }
        });
        // 副动作：长按可选「替换为双语对照」（原文 + 译文）。从分享（只读）进入时按钮隐藏，走不到这里。
        btnReplace.setContentDescription("替换原文（长按可选双语对照）");
        btnReplace.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                showReplaceMenu();
                return true;
            }
        });

        if (source.length() == 0) {
            setRetryEnabled(false);
            tvStatus.setText("没有收到选中文本：请先选中一段文字，再在菜单里点「AI 翻译」。");
        } else {
            doTranslate();
        }
    }

    @Override
    protected void onDestroy() {
        stopElapsed();
        cancelRunning();
        super.onDestroy();
    }

    /** 旋转后窗口宽度要按新屏幕重算（本 Activity 声明了 configChanges，不会重建）。 */
    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyWindowWidth(getWindow());
    }

    private void applyWindowWidth(Window win) {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        win.setLayout((int) (dm.widthPixels * 0.94f), ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    // ---------- 小工具 ----------

    private int styleIndex(Engine e) {
        String id = (e == null || e.style == null) ? "" : e.style;
        for (int i = 0; i < Prompts.STYLES.length; i++) {
            if (Prompts.STYLES[i].id.equals(id)) return i;
        }
        return Prompts.CUSTOM_STYLE_ID.equals(id) ? Prompts.STYLES.length : 0; // 未知/空按“通用”
    }

    private Engine currentEngine() {
        int pos = spEngine.getSelectedItemPosition();
        if (pos < 0 || pos >= engines.size()) return null;
        return engines.get(pos);
    }

    /** 切换引擎后，把风格下拉同步到该引擎自己的风格（不触发重译）。 */
    private void syncStyleSpinner() {
        Engine e = currentEngine();
        int idx = styleIndex(e);
        if (idx == spStyle.getSelectedItemPosition()) return;
        lastStylePos = idx;
        spStyle.setSelection(idx);
    }

    private void updateThinkLabel() {
        Engine e = currentEngine();
        if (e == null) {
            btnThink.setText("思考");
            btnThink.setEnabled(false);
            return;
        }
        btnThink.setEnabled(true);
        btnThink.setText("思考：" + e.thinkName());
    }

    private String langText() {
        return Prompts.langShort(store.targetLang());
    }

    private static String secs(long ms) {
        return String.format(Locale.CHINA, "%.1fs", ms / 1000.0);
    }

    /** 原文过长时的提醒（只提醒，不截断——截断译文比报错更难发现）。 */
    private String longNote() {
        return longSource ? "（原文 " + source.length() + " 字，可能超出模型上限，建议分段翻译）" : "";
    }

    /** 开始计时：状态行显示「正在用 X 翻译…（流式/整段）已用 0.0s」，之后每 500ms 刷新。 */
    private void startElapsed(String prefix) {
        stopElapsed();
        elapsedPrefix = prefix;
        elapsedStart = System.currentTimeMillis();
        elapsedOn = true;
        tvStatus.setText(elapsedPrefix + "0.0s" + keyWarnNote);
        tvStatus.post(elapsedTick);
    }

    /** 停表：onFinish / onDestroy / 重新发起翻译时必须调用，避免回调泄漏和状态行被旧计时器覆盖。 */
    private void stopElapsed() {
        elapsedOn = false;
        if (tvStatus != null) tvStatus.removeCallbacks(elapsedTick);
    }

    /**
     * 缺 Key 软预检（只提示不拦截）：公网接口没填 Key 时首次请求基本必然是 401，
     * 提前告诉用户去哪填；本地/内网（Ollama 等）无鉴权是合法的，不提示。
     */
    private String keyWarn(Engine e) {
        if (e == null || (e.key != null && e.key.length() > 0)) return "";
        if (!NetRules.needsApiKey(e.url)) return "";
        return " · ⚠ 「" + e.name + "」还没填 API Key：打开「轻译」→ 点引擎行填写（仍会继续尝试）";
    }

    /** 成功状态行补上「实际生效」的非默认设置：风格与思考（默认值不刷屏）。 */
    private String extraInfo(Engine e) {
        StringBuilder sb = new StringBuilder();
        if (e.style != null && e.style.length() > 0 && !"general".equals(e.style)) {
            sb.append(" · ").append(Prompts.styleName(e.style));
        }
        if (e.think == Engine.THINK_ON) sb.append(" · 思考开启");
        return sb.toString();
    }

    /** 对比模式状态行：完成数 + 失败数 + 语言（失败数只看块内文字容易漏）。 */
    private String batchStatus(Batch b) {
        return b.total + " 个引擎 · 已完成 " + b.done + "/" + b.total
                + (b.fail > 0 ? "（" + b.fail + " 失败）" : "")
                + " · " + langText() + longNote();
    }

    /** 禁用时同时压暗：否则「翻译中」的按钮看起来和可点的一模一样。 */
    private void setRetryEnabled(boolean on) {
        btnRetry.setEnabled(on);
        btnRetry.setAlpha(on ? 1f : 0.45f);
    }

    private void cancelRunning() {
        for (int i = 0; i < running.size(); i++) running.get(i).cancel();
        running.clear();
    }

    /** 按“流式开关”发请求；提示词按“这个引擎自己的风格”解析。返回的句柄用于取消。 */
    private TranslateClient.Cancel startTranslate(final Engine e, final TranslateClient.StreamCallback sink) {
        String prompt = Prompts.buildPrompt(e.style, e.customPrompt, store.targetLang(),
                store.mixedPromptOn());
        TranslateClient.Cancel c;
        if (store.streamOn()) {
            c = TranslateClient.translateStreamAsync(e, prompt, source, TranslateClient.TIMEOUT_SEC, sink);
        } else {
            c = TranslateClient.translateAsync(e, prompt, source, TranslateClient.TIMEOUT_SEC,
                    new TranslateClient.Callback() {
                        @Override
                        public void onDone(String text, String error) {
                            sink.onDone(text, error);
                        }

                        @Override
                        public void onIncomplete() {
                            sink.onIncomplete();
                        }
                    });
        }
        running.add(c);
        return c;
    }

    // ---------- 翻译 ----------

    private void doTranslate() {
        if (source.length() == 0) return;
        stopElapsed();
        keyWarnNote = "";
        if (engines.isEmpty()) {
            tvDst.setText("");
            tvStatus.setTextColor(getColor(R.color.text_hint));
            tvStatus.setText("还没有引擎：先打开「轻译」点「添加引擎」配置一个。");
            setRetryEnabled(false);
            return;
        }
        int pos = spEngine.getSelectedItemPosition();
        if (pos < 0 || pos >= engines.size()) pos = 0;
        lastTriggeredPos = pos;
        final Engine cur = engines.get(pos);
        store.setSelectedId(cur.id);

        final List<Engine> targets = store.multiMode() ? store.compareEngines() : null;

        cancelRunning(); // 旧请求直接断开，别让它继续烧 token

        setRetryEnabled(false);
        result = "";
        multiResults = null;

        if (targets == null || targets.size() <= 1) {
            // ---------------- 单引擎（流式打字机） ----------------
            // 对比模式只剩 1 个引擎时，不要再悄悄用它替换上方选中的引擎：
            // 否则卡片下拉选的是 A、实际请求发到 B，切风格/思考参数都像没反应。
            // 一律以引擎下拉框当前选中项为准。
            final Engine e = cur;
            boxResults.setVisibility(View.GONE);
            boxResults.removeAllViews();
            tvDst.setVisibility(View.VISIBLE);
            tvThink.setVisibility(View.GONE);
            tvThink.setText("");
            if (!e.isConfigured()) {
                tvDst.setText("");
                tvStatus.setTextColor(getColor(R.color.text_hint));
                tvStatus.setText("「" + e.name + "」还没填接口地址或模型：请打开「轻译」应用配置一下。");
                setRetryEnabled(true);
                return;
            }
            final int seq = ++reqSeq;
            tvDst.setText("…");
            tvStatus.setTextColor(getColor(R.color.text_hint));
            // 缺 Key 软预检：只提示不拦截（本地/内网无鉴权端点合法）
            keyWarnNote = keyWarn(e);
            // 关掉流式时译文整段才出现，慢引擎 30 秒界面毫无变化，看起来像卡死：显示模式 + 已用时
            startElapsed("正在用 " + e.name + " 翻译…（" + (store.streamOn() ? "流式" : "整段") + "）已用 ");
            startTranslate(e, new SingleSink(seq, e));
            return;
        }

        // ---------------- 多引擎并行（像欧路那样同时看多家结果） ----------------
        tvDst.setVisibility(View.GONE);
        tvDst.setText("");
        boxResults.setVisibility(View.VISIBLE);
        boxResults.removeAllViews();
        final int batchSeq = ++reqSeq;
        final Batch batch = new Batch();
        batch.total = targets.size();
        final List<Result> results = new ArrayList<Result>();
        for (int i = 0; i < targets.size(); i++) {
            final Engine e = targets.get(i);
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(0, dp(8), 0, dp(8));
            TextView head = new TextView(this);
            head.setText(e.name + (e.model.length() > 0 ? "  ·  " + e.model : "") + "  ·  " + e.typeName()
                    + (e.style == null || e.style.length() == 0 || "general".equals(e.style)
                       ? "" : "  ·  " + Prompts.styleName(e.style))
                    + (e.think == Engine.THINK_ON ? "  ·  思考开启" : ""));
            head.setTextSize(11);
            head.setTextColor(getColor(R.color.text_hint));
            final TextView body = new TextView(this);
            body.setTextSize(16);
            body.setLineSpacing(dp(4), 1f);
            body.setTextIsSelectable(true);
            body.setTextColor(getColor(R.color.text_main));
            body.setText(e.isConfigured() ? "…" : "未配置接口地址或模型");
            col.addView(head);
            col.addView(body);
            boxResults.addView(col);

            final Result r = new Result(e.name);
            results.add(r);
            if (!e.isConfigured()) {
                r.error = "未配置接口地址或模型";
                batch.done++;
                batch.fail++;
                continue;
            }
            // 对比结果一键「用这条 / 设为默认」：请求完成后再启用，避免把空结果采纳走。
            final Button btnUse = smallActionButton("用这条");
            final Button btnDefault = smallActionButton("设为默认");
            btnUse.setEnabled(false);
            btnUse.setAlpha(0.45f);
            btnDefault.setEnabled(false);
            btnDefault.setAlpha(0.45f);
            btnUse.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (r.text.length() == 0) {
                        toast("这一块还没有译文");
                        return;
                    }
                    if (readOnly) {
                        copyToClipboard(r.text);
                        toast("已复制「" + e.name + "」的译文");
                    } else {
                        replaceAndFinish(r.text);
                    }
                }
            });
            btnDefault.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    store.setSelectedId(e.id);
                    int at = indexOfEngine(e.id);
                    if (at >= 0) {
                        lastTriggeredPos = at; // 抑制 onItemSelected 触发的重译
                        spEngine.setSelection(at);
                        // 抑制了 onItemSelected，思考/风格控件得手动同步到新引擎，
                        // 否则下拉框已经是新引擎、两个控件还显示旧引擎的值。
                        updateThinkLabel();
                        syncStyleSpinner();
                    }
                    toast("已设为默认引擎：「" + e.name + "」");
                }
            });
            LinearLayout actions = new LinearLayout(this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setPadding(0, dp(2), 0, 0);
            actions.addView(btnUse);
            actions.addView(btnDefault);
            col.addView(actions);
            startTranslate(e, new MultiSink(batchSeq, e, head, body, r, batch, btnUse, btnDefault));
        }
        multiResults = results;
        tvStatus.setTextColor(getColor(R.color.text_hint));
        tvStatus.setText(batchStatus(batch));
        setRetryEnabled(true);
    }

    // ---------- 流式接收 ----------

    private static final class Batch {
        int total;
        int done;
        int fail;
    }

    /** 多引擎对比里单个引擎的结果。 */
    private static final class Result {
        final String name;
        String text = "";
        String error = null;

        Result(String name) {
            this.name = name;
        }
    }

    private abstract class BaseSink implements TranslateClient.StreamCallback {
        final int seq;
        final Engine eng;
        final long start = System.currentTimeMillis();
        /** 本次请求开始时这个引擎还“认”思考参数；只有它被服务商拒成 false 才值得落盘。 */
        final boolean thinkOkAtStart;
        /** 服务端明确说输出被 token 上限截断（finish_reason=length / stop_reason=max_tokens 等）。 */
        boolean truncated;
        final StringBuilder ans = new StringBuilder();
        final StringBuilder rea = new StringBuilder();
        private long lastFlush = 0;

        BaseSink(int seq, Engine eng) {
            this.seq = seq;
            this.eng = eng;
            this.thinkOkAtStart = eng.thinkParamOk;
        }

        @Override
        public final void onDelta(String d) {
            ans.append(d);
            maybeFlush(false);
        }

        @Override
        public final void onReasoning(String d) {
            // 只有用户显式把「思考」开到“开启”时才展示；否则模型自带的思考过程一律不显示
            if (eng.think != Engine.THINK_ON) return;
            rea.append(d);
            maybeFlush(false);
        }

        @Override
        public final void onDone(String full, String error) {
            if (reqSeq != seq) return;
            // 只落盘“本次请求探出来的降级结论”。请求开始时快照就不能用参数时反写没有任何意义，
            // 反而会把卡片/设置页刚置回的 true 又冲成 false（见思考开关状态同步的修复）。
            if (thinkOkAtStart && !eng.thinkParamOk) store.flushEngineFlags(eng);
            if (error == null && ans.length() == 0 && full != null && full.length() > 0) ans.append(full);
            // 收尾统一清洗：开场白 / 引号 / 代码块 / 思维链标签 / 结尾说明 全部剥掉
            String cleaned = TextCleaner.clean(ans.toString(), source);
            if (!cleaned.equals(ans.toString())) {
                ans.setLength(0);
                ans.append(cleaned);
            }
            render(true);
            onFinish(error);
        }

        @Override
        public final void onIncomplete() {
            truncated = true;
        }

        private void maybeFlush(boolean force) {
            if (reqSeq != seq) return;
            long now = System.currentTimeMillis();
            if (!force && now - lastFlush < 70) return; // 70ms 节流，太快反而闪烁
            lastFlush = now;
            render(false);
        }

        abstract void render(boolean finished);

        abstract void onFinish(String error);
    }

    /** 单引擎：译文打在 tvDst 上，思考过程打在 tvThink 上。 */
    private final class SingleSink extends BaseSink {
        SingleSink(int seq, Engine e) {
            super(seq, e);
        }

        @Override
        void render(boolean finished) {
            if (reqSeq != seq) return;
            if (rea.length() > 0) {
                tvThink.setVisibility(View.VISIBLE);
                tvThink.setText((finished ? "思考过程" : "思考中…") + "\n" + rea.toString());
            }
            String t = finished ? ans.toString() : TextCleaner.cleanPartial(ans.toString(), source);
            if (t.length() > 0) {
                tvDst.setText(finished ? t : t + "▍");
                result = t;
            }
        }

        @Override
        void onFinish(String error) {
            if (reqSeq != seq) return;
            stopElapsed();
            setRetryEnabled(true);
            if (error != null) {
                tvStatus.setTextColor(getColor(R.color.danger));
                tvStatus.setText("翻译失败： " + error
                        + (ans.length() > 0 ? "（以上为已收到的部分译文）" : "") + longNote() + keyWarnNote);
                if (ans.length() == 0) {
                    tvDst.setText("");
                    result = "";
                }
            } else {
                tvStatus.setTextColor(getColor(truncated ? R.color.warning : R.color.text_hint));
                tvStatus.setText(eng.name + " · " + secs(System.currentTimeMillis() - start)
                        + " · " + langText() + extraInfo(eng) + longNote() + keyWarnNote
                        + (truncated ? " · ⚠ 输出可能被模型上限截断，建议分段翻译" : ""));
            }
        }
    }

    /** 多引擎：每个引擎一块，各自流式刷新。 */
    private final class MultiSink extends BaseSink {
        private final TextView head;
        private final TextView body;
        private final Result res;
        private final Batch batch;
        private final Button btnUse;
        private final Button btnDefault;

        MultiSink(int seq, Engine e, TextView head, TextView body, Result res, Batch batch,
                  Button btnUse, Button btnDefault) {
            super(seq, e);
            this.head = head;
            this.body = body;
            this.res = res;
            this.batch = batch;
            this.btnUse = btnUse;
            this.btnDefault = btnDefault;
        }

        @Override
        void render(boolean finished) {
            if (reqSeq != seq) return;
            String t = finished ? ans.toString() : TextCleaner.cleanPartial(ans.toString());
            res.text = t;
            if (t.length() > 0) {
                body.setTextColor(getColor(R.color.text_main));
                body.setText(finished ? t : t + "▍");
            } else if (!finished) {
                body.setTextColor(getColor(R.color.text_hint));
                body.setText(rea.length() > 0 ? "思考中…" : "…");
            }
        }

        @Override
        void onFinish(String error) {
            if (reqSeq != seq) return;
            res.text = ans.toString();
            res.error = error;
            batch.done++;
            if (error != null) batch.fail++;
            // 块头补上实际耗时（失败也标，便于判断是超时还是秒拒）
            head.setText(head.getText() + "  ·  " + secs(System.currentTimeMillis() - start));
            // 只有成功且内容非空的块才能采纳：失败时 ans 可能是半截译文，
            // 回填后看不出“不完整”，比没有结果更危险。
            boolean adoptable = error == null && res.text.length() > 0;
            btnUse.setEnabled(adoptable);
            btnUse.setAlpha(adoptable ? 1f : 0.45f);
            btnDefault.setEnabled(true);
            btnDefault.setAlpha(1f);
            if (error != null) {
                body.setTextColor(getColor(R.color.danger));
                body.setText(ans.length() > 0 ? ans.toString() + "\n（失败： " + error + "）" : "失败： " + error);
            } else if (truncated) {
                // 结果可用但可能被截断：块内也标出来，避免复制走半截译文还以为完整
                body.setTextColor(getColor(R.color.warning));
                body.setText(ans.toString() + "\n⚠ 输出可能被模型上限截断，建议分段翻译");
            }
            tvStatus.setTextColor(getColor(R.color.text_hint));
            tvStatus.setText(batchStatus(batch));
        }
    }

    /** 当前可用的译文：单引擎取 result，多引擎取第一个「有结果且没失败」的块。 */
    private String bestTranslation() {
        if (result.length() > 0) return result;
        if (multiResults != null) {
            for (int i = 0; i < multiResults.size(); i++) {
                Result r = multiResults.get(i);
                if (r.error == null && r.text.length() > 0) return r.text;
            }
        }
        return "";
    }

    /** 写回宿主输入框并关闭卡片（只读/分享入口不走这里）。 */
    private void replaceAndFinish(String out) {
        Intent res = new Intent();
        res.putExtra(Intent.EXTRA_PROCESS_TEXT, (CharSequence) out);
        setResult(RESULT_OK, res);
        finish();
    }

    private void copyToClipboard(String s) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("轻译", s));
    }

    /** 「替换原文」长按菜单：只替换译文 / 替换为「原文 + 译文」双语对照。 */
    private void showReplaceMenu() {
        PopupMenu pm = new PopupMenu(this, btnReplace);
        pm.getMenu().add(0, 1, 0, "替换原文（仅译文）");
        pm.getMenu().add(0, 2, 1, "替换为双语对照（原文 + 译文）");
        pm.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            @Override
            public boolean onMenuItemClick(MenuItem item) {
                String out = bestTranslation();
                if (out.length() == 0) {
                    toast("还没有译文");
                    return true;
                }
                if (item.getItemId() == 2) out = source + "\n\n" + out;
                replaceAndFinish(out);
                return true;
            }
        });
        pm.show();
    }

    /** 对比块里的小动作按钮（统一小尺寸，避免多块结果时卡片被按钮撑得太高）。 */
    private Button smallActionButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(11);
        b.setTextColor(getColor(R.color.primary));
        b.setStateListAnimator(null);
        b.setBackgroundResource(R.drawable.btn_plain);
        b.setPadding(dp(10), dp(3), dp(10), dp(3));
        b.setMinimumWidth(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinHeight(0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(6));
        b.setLayoutParams(lp);
        return b;
    }

    /** 卡片里的 engines 快照与对比列表不是同一份对象，按 id 找下标。 */
    private int indexOfEngine(String id) {
        if (id == null) return -1;
        for (int i = 0; i < engines.size(); i++) {
            if (id.equals(engines.get(i).id)) return i;
        }
        return -1;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
