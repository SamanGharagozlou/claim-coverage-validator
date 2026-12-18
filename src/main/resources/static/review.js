"use strict";

const $ = id => document.getElementById(id);
const decisions = new Map([
  ["COVERED", ["Covered", "✓"]], ["PARTIAL", ["Partial", "◐"]],
  ["UNCERTAIN", ["Uncertain", "?"]], ["NOT_COVERED", ["Not covered", "×"]]
]);
const sources = {POLICY: "Policy", CLAIM: "Claim"};
const euro = new Intl.NumberFormat("en-IE", {style: "currency", currency: "EUR"});
function split(text) {
  const lines = text.split(/\r\n|[\n\r\v\f\u0085\u2028\u2029]/);
  if (lines.at(-1) === "") lines.pop();
  return lines;
}
const title = text => text[0].toUpperCase() + text.slice(1).toLowerCase();
let examples, documents, selected = "POLICY", editing = false, modified = false;
let current = null, previous = null, request = null;

function element(tag, text) {
  const node = document.createElement(tag);
  node.textContent = text;
  return node;
}

function status(message, error = false) {
  $("result").hidden = true;
  $("status").hidden = false;
  $("status").classList.toggle("error", error);
  $("status").textContent = message;
}

function ready() {
  $("assess").disabled = !!request || !documents.POLICY.trim() || !documents.CLAIM.trim();
  const count = split(documents[selected]).length;
  $("source").textContent = (modified || $("example").value === "blank" ? "Draft" : "Example") +
    " · " + count + (count === 1 ? " line" : " lines");
}

function showDocument(source, edit = false, group = null) {
  selected = source;
  editing = edit;
  for (const key of Object.keys(sources)) {
    $(key.toLowerCase()).setAttribute("aria-pressed", String(source === key));
  }
  $("lines").hidden = edit;
  $("editor").hidden = !edit;
  $("editButton").querySelector("span").textContent = edit ? "Done" : "Edit";
  $("position").textContent = edit ? "Editing " + sources[source].toLowerCase() : "";
  for (const button of $("citations").children) {
    button.setAttribute("aria-pressed", String(button === group?.button));
  }
  ready();
  if (edit) {
    $("editor").value = documents[source];
    $("editor").setAttribute("aria-label", sources[source] + " text");
    $("editor").focus();
    return;
  }
  const lines = $("lines");
  lines.replaceChildren();
  split(documents[source]).forEach((text, index) => {
    const row = element("div", text);
    row.className = "line";
    row.dataset.line = index + 1;
    if (group && index + 1 >= group.start && index + 1 <= group.end) row.classList.add("active");
    lines.append(row);
  });
  const first = lines.querySelector(".active");
  lines.scrollTop = 0;
  if (first) {
    $("position").textContent = group.label;
    lines.scrollTop = first.getBoundingClientRect().top - lines.getBoundingClientRect().top - lines.clientHeight / 3;
  }
}

function clearResult() {
  if (current) previous = current;
  current = null;
  $("citations").replaceChildren();
  for (const id of ["grant", "exclusions", "notes"]) $(id).replaceChildren();
  $("position").textContent = "";
  $("modalBody").replaceChildren();
}

function loadExample() {
  if (request) request.abort();
  const key = $("example").value;
  documents = {POLICY: key === "blank" ? "" : examples.policy, CLAIM: examples[key] || ""};
  clearResult();
  previous = null;
  modified = false;
  $("editor").value = "";
  showDocument("POLICY", key === "blank");
  status("Ready to assess\n" + (key === "blank" ? "Paste a policy and a claim in the two document tabs." :
    "Inspect the policy and claim, then select Assess coverage. You can edit either document to test a different outcome."));
}

$("editor").oninput = () => {
  documents[selected] = $("editor").value;
  modified = true;
  clearResult();
  ready();
  status("Documents changed\nAssess again to see the result for this version.");
};
$("policy").onclick = () => showDocument("POLICY", editing);
$("claim").onclick = () => showDocument("CLAIM", editing);
$("editButton").onclick = () => showDocument(selected, !editing);
$("example").onchange = loadExample;

function verify(result, ids, input) {
  const valid = value => typeof value === "string" && value.trim();
  const money = result.deductible;
  if (!decisions.has(result.decision) || typeof result.requires_review !== "boolean" ||
      !["LOW", "HIGH"].includes(result.confidence) || !valid(result.notes) ||
      !(result.applicable_coverage === null || valid(result.applicable_coverage)) ||
      !Array.isArray(result.applicable_exclusions) || !result.applicable_exclusions.every(
        e => valid(e?.clause) && ["APPLIED", "UNRESOLVED"].includes(e.status)) ||
      !(money === null || (money?.currency === "EUR" && Number.isFinite(money.amount) &&
        money.amount >= 0 && money.amount < 1e13)) || !Array.isArray(result.evidence)) {
    throw new Error("The assessment has missing or unsupported values. Check the API response.");
  }
  const lines = {POLICY: split(input.POLICY), CLAIM: split(input.CLAIM)};
  for (const e of result.evidence) {
    if (!e || !Object.hasOwn(lines, e.source_type) || ids[e.source_type] !== e.document_id ||
        !valid(e.field) || typeof e.quote !== "string" || !Number.isInteger(e.line) ||
        e.line < 1 || lines[e.source_type][e.line - 1] !== e.quote) {
      throw new Error("A citation did not match its uploaded document and line. Check both sources.");
    }
  }
}

function citations(result) {
  const groups = [];
  for (const e of result.evidence) {
    const last = groups.at(-1);
    if (last && last.source === e.source_type && last.field === e.field && last.end + 1 === e.line) {
      last.end = e.line;
    } else {
      groups.push({source: e.source_type, field: e.field, start: e.line, end: e.line});
    }
  }
  // Prioritize clauses named by the API. Other policy citations may be context only.
  const exclusions = new Set(result.applicable_exclusions.map(e => e.clause));
  function rank(group) {
    if (group.source === "CLAIM") return 3;
    if (exclusions.has(group.field)) return 0;
    if (group.field === result.applicable_coverage) return 1;
    return group.field === "Special conditions" ? 2 : 4;
  }
  groups.sort((a, b) => rank(a) - rank(b));
  $("count").textContent = result.evidence.length + " cited lines";
  for (const g of groups) {
    g.label = sources[g.source] + " L" + g.start + (g.end === g.start ? "" : "–" + g.end);
    const button = element("button", g.field[0].toUpperCase() + g.field.slice(1));
    button.prepend(element("span", g.label));
    g.button = button;
    button.onclick = () => {
      showDocument(g.source, false, g);
      $("documents").scrollIntoView({block: "nearest"});
    };
    $("citations").append(button);
  }
  // Link exact policy references in the server's wording only when the cited location is unique.
  for (const id of ["notes", "grant", "exclusions"]) {
    const node = $(id);
    const parts = node.textContent.split(/\b(Article \d+(?:\.\d+)*|Special conditions|Policy line \d+)\b/g);
    node.replaceChildren(...parts.map((part, i) => {
      if (i % 2 === 0) return part;
      const matches = groups.filter(g => g.source === "POLICY" && g.field === part);
      if (matches.length !== 1) return part;
      const link = element("button", part);
      link.className = "reference";
      link.title = "Show " + matches[0].label;
      link.onclick = matches[0].button.onclick;
      return link;
    }));
  }
  $("citations").scrollTop = 0;
  showDocument(groups[0]?.source || selected, false, groups[0]);
}

function display(r) {
  const amount = r.deductible !== null ? euro.format(r.deductible.amount) :
    r.decision === "NOT_COVERED" ? "N/A" : "Unresolved";
  const clauses = r.applicable_exclusions.map(e => e.clause + " · " + title(e.status));
  return {
    verdict: decisions.get(r.decision)[0], amount,
    confidence: title(r.confidence), review: r.requires_review ? "Required" : "No",
    grant: r.applicable_coverage || "Unidentified", exclusions: clauses.join(", ") || "None flagged",
    notes: r.notes
  };
}

function render() {
  const r = current.result;
  $("status").hidden = true;
  $("result").hidden = false;
  $("result").querySelector(".summary").dataset.state = r.decision;
  $("mark").textContent = decisions.get(r.decision)[1];
  $("reason").textContent = r.requires_review ? "Why review is needed" : "Decision rationale";
  $("review").classList.toggle("required", r.requires_review);
  for (const [key, value] of Object.entries(display(r))) $(key).textContent = value;
  $("compare").hidden = !previous;
  citations(r);
}

async function post(path, body, expected, signal) {
  const response = await fetch("/" + path, {method: "POST", redirect: "error", signal,
    headers: {"Content-Type": "application/json"}, body: JSON.stringify(body)});
  if (response.status !== expected) {
    if (response.status === 503) {
      const problem = await response.json().catch(() => null);
      if (problem?.code === "STORAGE_FULL") {
        throw new Error("Document storage is full. Existing IDs still work. Restarting clears all uploads.");
      }
    }
    const advice = {400: "Check for empty or malformed inputs.", 403: "Check server review settings.",
      413: "Reduce the document size.", 422: "The policy numbers conflict. Check both documents.",
      502: "The review response could not be used.", 503: "The review service is unavailable."};
    throw new Error("HTTP " + response.status + " on /" + path + ". " + (advice[response.status] || "Check the service."));
  }
  return response.json();
}

$("assess").onclick = async () => {
  if (request) return;
  clearResult();
  const input = {...documents};
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 30000);
  request = controller;
  showDocument(selected);
  for (const id of ["example", "editButton"]) $(id).disabled = true;
  status("Assessing coverage…\nChecking this policy and claim.");
  try {
    const {signal} = controller;
    const ids = {};
    for (const [key, path] of [["POLICY", "policies"], ["CLAIM", "claims"]]) {
      const upload = await post(path, {text: input[key]}, 201, signal);
      const id = upload[key.toLowerCase() + "_id"];
      if (typeof id !== "string" || !id.trim() || id === ids.POLICY) throw new Error("Invalid document ID.");
      ids[key] = id;
    }
    const result = await post("validate", {policy_id: ids.POLICY, claim_id: ids.CLAIM}, 200, signal);
    verify(result, ids, input);
    current = {input, result};
    render();
  } catch (error) {
    current = null;
    const detail = controller.signal.aborted ? "Request timed out." :
      error instanceof TypeError || error instanceof SyntaxError ? "Check that the local service is running." : error.message;
    status("Assessment unavailable\n" + detail, true);
  } finally {
    clearTimeout(timeout);
    request = null;
    for (const id of ["example", "editButton"]) $(id).disabled = false;
    ready();
    if (matchMedia("(max-width:820px)").matches) document.querySelector("aside").scrollIntoView();
  }
};

function openDialog(heading, ...children) {
  $("modalHeading").textContent = heading;
  $("modalBody").replaceChildren(...children);
  document.querySelector("dialog").showModal();
}
$("close").onclick = () => document.querySelector("dialog").close();
$("json").onclick = () => openDialog("Assessment JSON", element("pre", JSON.stringify(current.result, null, 2)));
$("helpButton").onclick = () => openDialog("How to use",
  element("p", "Start the local server with CLAIM_REVIEW_MODE=off. Choose an example or paste two synthetic documents. Switching examples discards edits and comparison history."),
  element("p", "Assess coverage uploads both texts to this service. Select any citation to check its source. A quoted clause can be context. Check the exclusions list to see whether it applies."),
  element("p", "For the ferry case, change ‘Third party insured: Yes’ to ‘Third party insured: Unknown’. Assess again and compare. Coverage can remain clear while the deductible needs review."),
  element("p", "Confidence is a rule-based label, without a probability estimate. Refreshing clears the browser view. Restart the service to clear its in-memory uploads."));
$("compare").onclick = () => {
  const before = display(previous.result), after = display(current.result);
  const table = document.createElement("table");
  const headings = {verdict: "Decision", amount: "Deductible", confidence: "Confidence", review: "Review",
    grant: "Coverage", exclusions: "Exclusions", notes: "Notes"};
  table.insertRow().append(...["Field", "Previous", "Current"].map(t => element("th", t)));
  const changed = Object.keys(sources).filter(k => previous.input[k] !== current.input[k]);
  if (changed.length === 1) {
    const source = changed[0];
    const left = split(previous.input[source]), right = split(current.input[source]);
    const differences = left.map((text, i) => text === right[i] ? -1 : i).filter(i => i >= 0);
    if (left.length === right.length && differences.length === 1) {
      const i = differences[0];
      const row = table.insertRow();
      row.className = "changed";
      row.append(element("th", sources[source] + " L" + (i + 1)),
        element("td", left[i] || "(blank)"), element("td", right[i] || "(blank)"));
    }
  }
  for (const [key, name] of Object.entries(headings)) {
    const row = table.insertRow();
    if (before[key] !== after[key]) row.className = "changed";
    row.append(element("th", name), element("td", before[key]), element("td", after[key]));
  }
  openDialog("Compare assessments", element("p", changed.length ? changed.map(k => sources[k]).join(" and ") + " changed." : "Same inputs."), table);
};

async function initialize() {
  try {
    const response = await fetch("review-examples.json", {redirect: "error"});
    if (!response.ok) throw new Error();
    examples = await response.json();
    $("example").disabled = $("editButton").disabled = false;
    $("example").value = "queue";
    loadExample();
  } catch {
    status("Examples unavailable\nOpen /review.html through the running local service.", true);
  }
}
initialize();
