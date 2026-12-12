const URGENT_PATTERNS = [
  /\burgent[ea]?\b/i,
  /\bprazo\b/i,
  /\bcurto[- ]?circuito\b/i,
  /\bprefeit[oa]\b/i,
  /\bhoje\b.*\b\d{1,2}h\b/i,
  /\bcorrigir\b/i,
  /\bparado\b/i,
  /\bor[çc]amento\b/i,
  /\bproposta\b/i,
  /\bcontratar\b/i,
  /@leandro/i
];

const ENGINEERING_PATTERNS = [
  /\b(bug|erro|falha|deploy|build|commit|pr|pull request|github|vercel|codigo|código|api|backend|android|apk|refatorar|teste|ci)\b/i
];
const BROWSER_PATTERNS = [
  /\b(site|portal|formul[áa]rio|painel|login|navegador|link|checkout|sistema web)\b/i
];
const RESEARCH_PATTERNS = [
  /\b(pesquisa|benchmark|mercado|concorr[êe]ncia|relat[óo]rio|comparativo|estudo)\b/i
];

export function inferTargetAgent({source = 'whatsapp', text = ''}) {
  const clean = String(text || '');
  if (ENGINEERING_PATTERNS.some(re => re.test(clean))) return 'ENGENHARIA';
  if (BROWSER_PATTERNS.some(re => re.test(clean))) return 'NAVEGADOR';
  if (RESEARCH_PATTERNS.some(re => re.test(clean))) return 'PESQUISA';
  if (source === 'whatsapp') return 'COMUNICACAO';
  return 'ORQUESTRADOR';
}

export function heuristicTriage({source = 'whatsapp', contactName = '', text = '', isGroup = false}) {
  const cleanText = String(text || '').trim();
  const isUrgent = URGENT_PATTERNS.some(re => re.test(cleanText));
  const urgency = isUrgent ? 'URGENT' : (isGroup ? 'BRIEFING' : 'BRIEFING');
  const label = contactName || 'Contato';
  const title = isUrgent
    ? `Urgente: ${label}`
    : `Nova mensagem de ${label}`;
  const summary = cleanText.length > 260
    ? `${cleanText.slice(0, 257)}...`
    : (cleanText || 'Nova atividade detectada sem texto legível.');

  const suggestedReply = source === 'whatsapp'
    ? `Olá${contactName && !isGroup ? `, ${contactName.split(' ')[0]}` : ''}! Recebi sua mensagem e já estou verificando — te retorno em seguida.`
    : null;
  const targetAgent = inferTargetAgent({source, text: cleanText});
  const delegationBrief = targetAgent === 'ENGENHARIA'
    ? `Investigar demanda técnica/código relacionada a ${label} e preparar correção ou PR para revisão.`
    : targetAgent === 'NAVEGADOR'
      ? `Verificar portal ou fluxo web mencionado por ${label} e coletar evidências.`
      : targetAgent === 'PESQUISA'
        ? `Levantar dados e comparativo sobre o tema enviado por ${label}.`
        : targetAgent === 'COMUNICACAO'
          ? `Revisar e enviar resposta aprovada para ${label} no WhatsApp.`
          : `Coordenar próximos passos sobre a atualização de ${label}.`;

  return {
    urgency,
    title,
    summary,
    suggestedReply,
    actionType: source === 'whatsapp' ? 'WHATSAPP_REPLY' : 'NONE',
    targetAgent,
    delegationBrief,
    usedModel: 'heuristic-fallback'
  };
}

export async function triageEvent(input, {env = process.env, fetcher = fetch} = {}) {
  const apiKey = (env.GEMINI_API_KEY || '').trim();
  if (!apiKey || apiKey.length < 30) {
    return heuristicTriage(input);
  }

  const model = (env.PROACTIVE_TRIAGE_MODEL || 'gemini-2.5-flash').trim();
  const endpoint = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(model)}:generateContent`;
  const prompt = [
    'Você é o motor de triagem proativa do assistente pessoal de Leandro Carlos.',
    'Classifique a novidade abaixo em JSON estrito com as chaves:',
    '{"urgency":"URGENT|BRIEFING|SILENT","title":"max 70 chars","summary":"1-2 frases objetivas em PT-BR","suggestedReply":"rascunho curto e natural no tom de Leandro ou null","targetAgent":"ORQUESTRADOR|COMUNICACAO|ENGENHARIA|NAVEGADOR|PESQUISA","delegationBrief":"1 frase sobre o que o agente especialista deve executar"}',
    'Regras:',
    '- URGENT: prazo curto hoje, cobrança direta/fiscalização, falha crítica ou lead comercial quente pedindo orçamento/proposta.',
    '- BRIEFING: atualização normal de trabalho/grupo ou mensagem comum sem pressa imediata.',
    '- SILENT: ruído, figurinha, "ok", bom dia genérico em grupo.',
    `Origem: ${input.source || 'whatsapp'}`,
    `Contato/Grupo: ${input.contactName || 'Desconhecido'}`,
    `Grupo: ${input.isGroup ? 'sim' : 'não'}`,
    `Conteúdo: ${String(input.text || '').slice(0, 1200)}`
  ].join('\n');

  try {
    const resp = await fetcher(endpoint, {
      method: 'POST',
      headers: {'x-goog-api-key': apiKey, 'Content-Type': 'application/json'},
      body: JSON.stringify({
        contents: [{parts: [{text: prompt}]}],
        generationConfig: {
          responseMimeType: 'application/json',
          temperature: 0.2,
          maxOutputTokens: 320
        }
      }),
      signal: AbortSignal.timeout(10000)
    });
    if (!resp.ok) {
      return heuristicTriage(input);
    }
    const data = await resp.json();
    const raw = data?.candidates?.[0]?.content?.parts?.[0]?.text || '';
    const parsed = JSON.parse(raw);
    const urgency = ['URGENT', 'BRIEFING', 'SILENT'].includes(parsed.urgency)
      ? parsed.urgency
      : 'BRIEFING';
    const validAgents = ['ORQUESTRADOR', 'COMUNICACAO', 'ENGENHARIA', 'NAVEGADOR', 'PESQUISA'];
    const targetAgent = validAgents.includes(parsed.targetAgent)
      ? parsed.targetAgent
      : inferTargetAgent(input);
    return {
      urgency,
      title: String(parsed.title || `Atualização: ${input.contactName || 'Radar'}`).slice(0, 140),
      summary: String(parsed.summary || input.text || '').slice(0, 1000),
      suggestedReply: parsed.suggestedReply ? String(parsed.suggestedReply).slice(0, 1500) : null,
      actionType: input.source === 'whatsapp' && parsed.suggestedReply ? 'WHATSAPP_REPLY' : 'NONE',
      targetAgent,
      delegationBrief: parsed.delegationBrief ? String(parsed.delegationBrief).slice(0, 600) : null,
      usedModel: model
    };
  } catch {
    return heuristicTriage(input);
  }
}
