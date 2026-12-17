(function () {
  "use strict";

  const STORAGE_KEY = "ortak_hesap_state_v1";

  const state = {
    step: 1, // 1: Kişi sayısı, 2: Harcamalar, 3: Sonuç
    peopleCount: 0,
    expenses: [], // [{ id, amountCents, desc }]
    nextId: 1
  };

  // DOM elemanları
  const el = {
    topbarSub: document.getElementById("topbarSub"),
    dotStep1: document.getElementById("dotStep1"),
    dotStep2: document.getElementById("dotStep2"),
    dotStep3: document.getElementById("dotStep3"),
    line12: document.getElementById("line12"),
    line23: document.getElementById("line23"),

    screenPeople: document.getElementById("screenPeople"),
    inputPeople: document.getElementById("inputPeople"),
    btnPeopleMinus: document.getElementById("btnPeopleMinus"),
    btnPeoplePlus: document.getElementById("btnPeoplePlus"),
    btnPeopleNext: document.getElementById("btnPeopleNext"),
    peopleError: document.getElementById("peopleError"),
    quickChips: Array.from(document.querySelectorAll(".chip[data-people]")),

    screenExpenses: document.getElementById("screenExpenses"),
    livePerPerson: document.getElementById("livePerPerson"),
    livePeopleLabel: document.getElementById("livePeopleLabel"),
    btnEditPeople: document.getElementById("btnEditPeople"),
    liveTotal: document.getElementById("liveTotal"),
    liveCount: document.getElementById("liveCount"),
    livePreviewBar: document.getElementById("livePreviewBar"),
    livePreviewValue: document.getElementById("livePreviewValue"),

    entryNumberBadge: document.getElementById("entryNumberBadge"),
    inputAmount: document.getElementById("inputAmount"),
    inputDesc: document.getElementById("inputDesc"),
    expenseError: document.getElementById("expenseError"),
    btnAddContinue: document.getElementById("btnAddContinue"),
    btnFinishExpenses: document.getElementById("btnFinishExpenses"),

    listCountPill: document.getElementById("listCountPill"),
    expenseListEmpty: document.getElementById("expenseListEmpty"),
    expenseList: document.getElementById("expenseList"),

    screenResult: document.getElementById("screenResult"),
    resultPerPerson: document.getElementById("resultPerPerson"),
    resultTotal: document.getElementById("resultTotal"),
    resultPeople: document.getElementById("resultPeople"),
    resultItemCount: document.getElementById("resultItemCount"),
    roundingNote: document.getElementById("roundingNote"),
    btnShareSummary: document.getElementById("btnShareSummary"),
    btnCopySummary: document.getElementById("btnCopySummary"),
    btnBackToExpenses: document.getElementById("btnBackToExpenses"),
    resultListCount: document.getElementById("resultListCount"),
    resultList: document.getElementById("resultList"),
    btnTaskComplete: document.getElementById("btnTaskComplete"),

    toast: document.getElementById("toast")
  };

  let toastTimer = null;

  // Para formatlama (Türkçe: 1.250,50 ₺)
  const trNumberFmt = new Intl.NumberFormat("tr-TR", {
    minimumFractionDigits: 2,
    maximumFractionDigits: 2
  });

  function formatTL(amountValue) {
    const safe = Number.isFinite(amountValue) ? amountValue : 0;
    return trNumberFmt.format(safe) + " ₺";
  }

  function formatCents(cents) {
    return formatTL((cents || 0) / 100);
  }

  // Türkçe ve uluslararası ondalık girişlerini akıllıca çözümler:
  // "125", "125,5", "125.50", "1.250,50", "1,250.50"
  function parseAmountToCents(raw) {
    if (typeof raw !== "string") return null;
    let s = raw.trim().replace(/\s+/g, "").replace(/₺/g, "");
    if (!s) return null;

    // Sadece rakam, nokta ve virgül kabul et
    if (!/^[0-9.,]+$/.test(s)) return null;

    const lastComma = s.lastIndexOf(",");
    const lastDot = s.lastIndexOf(".");

    if (lastComma !== -1 && lastDot !== -1) {
      // Hangisi en sağdaysa o ondalık ayırıcıdır
      if (lastComma > lastDot) {
        s = s.replace(/\./g, "").replace(",", ".");
      } else {
        s = s.replace(/,/g, "");
      }
    } else if (lastComma !== -1) {
      const parts = s.split(",");
      if (parts.length === 2) {
        s = parts[0] + "." + parts[1];
      } else {
        // Birden fazla virgül varsa binlik ayırıcı olarak temizle
        s = s.replace(/,/g, "");
      }
    } else if (lastDot !== -1) {
      const parts = s.split(".");
      if (parts.length > 2) {
        // 1.250.000 gibi binlik nokta kullanımı
        s = s.replace(/\./g, "");
      } else if (parts.length === 2 && parts[1].length === 3 && parts[0].length >= 1 && parts[0] !== "0") {
        // Türkiye'de "1.250" genelde 1250 TL olarak yazılır; ancak ondalık mı binlik mi?
        // 1.250 -> 1250, 0.250 -> 0.25 olarak yorumlamak en doğal yaklaşımdır.
        // Yine de kullanıcı "12.50" veya "12.5" yazarsa 12.50 olarak kalır.
        s = parts[0] + parts[1];
      }
    }

    const num = Number(s);
    if (!Number.isFinite(num) || num <= 0) return null;
    const cents = Math.round(num * 100);
    if (cents <= 0 || cents > 99999999999) return null;
    return cents;
  }

  function parsePeopleCount(raw) {
    const clean = String(raw || "").replace(/[^0-9]/g, "");
    if (!clean) return 0;
    const n = parseInt(clean, 10);
    if (!Number.isFinite(n) || n < 1 || n > 9999) return 0;
    return n;
  }

  function getTotalCents() {
    let total = 0;
    for (let i = 0; i < state.expenses.length; i++) {
      total += state.expenses[i].amountCents;
    }
    return total;
  }

  function hapticTap() {
    try {
      if (window.AndroidBridge && typeof window.AndroidBridge.hapticTick === "function") {
        window.AndroidBridge.hapticTick();
        return;
      }
      if (navigator.vibrate) {
        navigator.vibrate(14);
      }
    } catch (_) {
      // Yoksay
    }
  }

  function showToast(message) {
    el.toast.textContent = message;
    el.toast.classList.remove("hidden");
    if (toastTimer) clearTimeout(toastTimer);
    toastTimer = setTimeout(function () {
      el.toast.classList.add("hidden");
    }, 2600);
  }

  function showInlineError(targetEl, message, shakeTarget) {
    targetEl.textContent = message;
    targetEl.classList.remove("hidden");
    if (shakeTarget) {
      shakeTarget.classList.remove("shake");
      void shakeTarget.offsetWidth;
      shakeTarget.classList.add("shake");
    }
  }

  function clearInlineError(targetEl) {
    targetEl.textContent = "";
    targetEl.classList.add("hidden");
  }

  function persistState() {
    const payload = JSON.stringify({
      step: state.step,
      peopleCount: state.peopleCount,
      expenses: state.expenses,
      nextId: state.nextId
    });
    try {
      localStorage.setItem(STORAGE_KEY, payload);
    } catch (_) {
      // Yoksay
    }
    try {
      if (window.AndroidBridge && typeof window.AndroidBridge.saveState === "function") {
        window.AndroidBridge.saveState(payload);
      }
    } catch (_) {
      // Yoksay
    }
  }

  function clearPersistedState() {
    try {
      localStorage.removeItem(STORAGE_KEY);
    } catch (_) {
      // Yoksay
    }
    try {
      if (window.AndroidBridge && typeof window.AndroidBridge.clearState === "function") {
        window.AndroidBridge.clearState();
      }
    } catch (_) {
      // Yoksay
    }
  }

  function loadPersistedState() {
    let raw = "";
    try {
      if (window.AndroidBridge && typeof window.AndroidBridge.loadState === "function") {
        raw = window.AndroidBridge.loadState() || "";
      }
    } catch (_) {
      // Yoksay
    }
    if (!raw) {
      try {
        raw = localStorage.getItem(STORAGE_KEY) || "";
      } catch (_) {
        // Yoksay
      }
    }
    if (!raw) return;

    try {
      const data = JSON.parse(raw);
      if (data && typeof data === "object") {
        const p = parsePeopleCount(data.peopleCount);
        const list = Array.isArray(data.expenses)
          ? data.expenses.filter(function (item) {
              return item && typeof item.amountCents === "number" && item.amountCents > 0;
            })
          : [];
        state.peopleCount = p;
        state.expenses = list;
        state.nextId = typeof data.nextId === "number" && data.nextId > 0 ? data.nextId : list.length + 1;
        if (p >= 1 && (data.step === 2 || data.step === 3)) {
          state.step = data.step === 3 && list.length === 0 ? 2 : data.step;
        } else {
          state.step = 1;
        }
      }
    } catch (_) {
      // Bozuk veri varsa temiz başla
    }
  }

  function updateStepIndicator() {
    const s = state.step;
    el.dotStep1.className = "step-dot" + (s === 1 ? " active" : " done");
    el.dotStep2.className = "step-dot" + (s === 2 ? " active" : s > 2 ? " done" : "");
    el.dotStep3.className = "step-dot" + (s === 3 ? " active" : "");
    el.line12.className = "step-line" + (s >= 2 ? " done" : "");
    el.line23.className = "step-line" + (s >= 3 ? " done" : "");

    if (s === 1) {
      el.topbarSub.textContent = "Kişi sayısını belirleyin";
    } else if (s === 2) {
      el.topbarSub.textContent = state.peopleCount + " kişi için harcama girişi";
    } else {
      el.topbarSub.textContent = "Kişi başı ödeme özeti";
    }
  }

  function updateQuickChips() {
    const current = parsePeopleCount(el.inputPeople.value);
    el.quickChips.forEach(function (chip) {
      const val = parseInt(chip.getAttribute("data-people"), 10);
      chip.classList.toggle("selected", val === current);
    });
  }

  function updateLivePreview() {
    if (state.step !== 2 || state.peopleCount < 1) {
      el.livePreviewBar.classList.add("hidden");
      return;
    }
    const typedCents = parseAmountToCents(el.inputAmount.value);
    if (typedCents && typedCents > 0) {
      const projectedTotal = getTotalCents() + typedCents;
      const projectedPerPerson = projectedTotal / 100 / state.peopleCount;
      el.livePreviewValue.textContent = formatTL(projectedPerPerson);
      el.livePreviewBar.classList.remove("hidden");
    } else {
      el.livePreviewBar.classList.add("hidden");
    }
  }

  function renderExpensesScreen() {
    const totalCents = getTotalCents();
    const count = state.expenses.length;
    const perPerson = state.peopleCount > 0 ? totalCents / 100 / state.peopleCount : 0;

    el.livePerPerson.textContent = formatTL(perPerson);
    el.livePeopleLabel.textContent = state.peopleCount + " Kişi";
    el.liveTotal.textContent = formatCents(totalCents);
    el.liveCount.textContent = String(count);
    el.entryNumberBadge.textContent = (count + 1) + ". Harcama";
    el.listCountPill.textContent = count + " kayıt";

    updateLivePreview();

    if (count === 0) {
      el.expenseListEmpty.classList.remove("hidden");
      el.expenseList.classList.add("hidden");
      el.expenseList.innerHTML = "";
      return;
    }

    el.expenseListEmpty.classList.add("hidden");
    el.expenseList.classList.remove("hidden");
    el.expenseList.innerHTML = "";

    // En son eklenen en üstte görünür, numarası gerçek sırasını korur (#3, #2, #1)
    for (let i = count - 1; i >= 0; i--) {
      const item = state.expenses[i];
      const seqNum = i + 1;
      const li = document.createElement("li");
      li.className = "expense-item";

      const left = document.createElement("div");
      left.className = "expense-item-left";

      const badge = document.createElement("span");
      badge.className = "item-index";
      badge.textContent = "#" + seqNum;

      const info = document.createElement("div");
      info.className = "item-info";

      const desc = document.createElement("div");
      const hasDesc = Boolean(item.desc && item.desc.trim());
      desc.className = "item-desc" + (hasDesc ? "" : " is-default");
      desc.textContent = hasDesc ? item.desc.trim() : "Malzeme #" + seqNum;

      const share = document.createElement("div");
      share.className = "item-per-person";
      const itemPerPerson = item.amountCents / 100 / state.peopleCount;
      share.textContent = "Kişi başı: " + formatTL(itemPerPerson);

      info.appendChild(desc);
      info.appendChild(share);
      left.appendChild(badge);
      left.appendChild(info);

      const right = document.createElement("div");
      right.className = "expense-item-right";

      const amt = document.createElement("span");
      amt.className = "item-amount";
      amt.textContent = formatCents(item.amountCents);

      const delBtn = document.createElement("button");
      delBtn.type = "button";
      delBtn.className = "btn-delete-item";
      delBtn.setAttribute("aria-label", seqNum + ". harcamayı sil");
      delBtn.textContent = "✕";
      delBtn.addEventListener("click", function () {
        deleteExpense(item.id);
      });

      right.appendChild(amt);
      right.appendChild(delBtn);

      li.appendChild(left);
      li.appendChild(right);
      el.expenseList.appendChild(li);
    }
  }

  function renderResultScreen() {
    const totalCents = getTotalCents();
    const count = state.expenses.length;
    const exactPerPerson = state.peopleCount > 0 ? totalCents / 100 / state.peopleCount : 0;
    const roundedPerPersonCents = Math.round(exactPerPerson * 100);
    const diffCents = Math.abs(roundedPerPersonCents * state.peopleCount - totalCents);

    el.resultPerPerson.textContent = formatTL(exactPerPerson);
    el.resultTotal.textContent = formatCents(totalCents);
    el.resultPeople.textContent = state.peopleCount + " Kişi";
    el.resultItemCount.textContent = String(count);
    el.resultListCount.textContent = count + " kalem";

    if (diffCents > 0) {
      el.roundingNote.textContent =
        "Not: Eşit bölünmede kuruş yuvarlaması nedeniyle toplamda " +
        formatCents(diffCents) +
        " fark oluşur.";
      el.roundingNote.classList.remove("hidden");
    } else {
      el.roundingNote.classList.add("hidden");
    }

    el.resultList.innerHTML = "";
    for (let i = 0; i < count; i++) {
      const item = state.expenses[i];
      const seqNum = i + 1;
      const li = document.createElement("li");
      li.className = "expense-item";

      const left = document.createElement("div");
      left.className = "expense-item-left";

      const badge = document.createElement("span");
      badge.className = "item-index";
      badge.textContent = "#" + seqNum;

      const info = document.createElement("div");
      info.className = "item-info";

      const desc = document.createElement("div");
      const hasDesc = Boolean(item.desc && item.desc.trim());
      desc.className = "item-desc" + (hasDesc ? "" : " is-default");
      desc.textContent = hasDesc ? item.desc.trim() : "Malzeme #" + seqNum;

      const share = document.createElement("div");
      share.className = "item-per-person";
      share.textContent = "Kişi başı: " + formatTL(item.amountCents / 100 / state.peopleCount);

      info.appendChild(desc);
      info.appendChild(share);
      left.appendChild(badge);
      left.appendChild(info);

      const right = document.createElement("div");
      right.className = "expense-item-right";

      const amt = document.createElement("span");
      amt.className = "item-amount";
      amt.textContent = formatCents(item.amountCents);

      right.appendChild(amt);
      li.appendChild(left);
      li.appendChild(right);
      el.resultList.appendChild(li);
    }
  }

  function render() {
    updateStepIndicator();
    el.screenPeople.classList.toggle("hidden", state.step !== 1);
    el.screenExpenses.classList.toggle("hidden", state.step !== 2);
    el.screenResult.classList.toggle("hidden", state.step !== 3);

    if (state.step === 1) {
      el.inputPeople.value = state.peopleCount > 0 ? String(state.peopleCount) : "";
      updateQuickChips();
      clearInlineError(el.peopleError);
    } else if (state.step === 2) {
      clearInlineError(el.expenseError);
      renderExpensesScreen();
    } else if (state.step === 3) {
      renderResultScreen();
    }
  }

  function goToStep(step, focusField) {
    state.step = step;
    persistState();
    render();
    window.scrollTo({ top: 0, behavior: "smooth" });
    if (focusField) {
      setTimeout(function () {
        try {
          focusField.focus();
        } catch (_) {
          // Yoksay
        }
      }, 120);
    }
  }

  function handlePeopleSubmit() {
    const count = parsePeopleCount(el.inputPeople.value);
    if (count < 1) {
      showInlineError(el.peopleError, "Lütfen en az 1 kişi girin.", el.inputPeople.parentElement);
      el.inputPeople.focus();
      return;
    }
    clearInlineError(el.peopleError);
    state.peopleCount = count;
    hapticTap();
    goToStep(2, el.inputAmount);
  }

  function tryAppendCurrentInput() {
    const rawAmount = el.inputAmount.value.trim();
    const rawDesc = el.inputDesc.value.trim();

    if (!rawAmount) {
      return { status: "empty" };
    }

    const cents = parseAmountToCents(rawAmount);
    if (!cents) {
      return { status: "invalid" };
    }

    state.expenses.push({
      id: state.nextId++,
      amountCents: cents,
      desc: rawDesc
    });

    el.inputAmount.value = "";
    el.inputDesc.value = "";
    clearInlineError(el.expenseError);
    persistState();
    return { status: "added", cents: cents };
  }

  function handleAddContinue() {
    const res = tryAppendCurrentInput();
    if (res.status === "empty") {
      showInlineError(el.expenseError, "Lütfen bir harcama tutarı girin.", el.inputAmount.parentElement);
      el.inputAmount.focus();
      return;
    }
    if (res.status === "invalid") {
      showInlineError(el.expenseError, "Geçerli bir tutar girin (örn: 125 veya 125,50).", el.inputAmount.parentElement);
      el.inputAmount.focus();
      return;
    }

    hapticTap();
    renderExpensesScreen();
    showToast(state.expenses.length + ". harcama eklendi (" + formatCents(res.cents) + ")");
    el.inputAmount.focus();
  }

  function handleFinishExpenses() {
    const rawAmount = el.inputAmount.value.trim();
    if (rawAmount) {
      const res = tryAppendCurrentInput();
      if (res.status === "invalid") {
        showInlineError(el.expenseError, "Girilen tutar geçersiz. Lütfen düzeltin veya silin.", el.inputAmount.parentElement);
        el.inputAmount.focus();
        return;
      }
    }

    if (state.expenses.length === 0) {
      showInlineError(el.expenseError, "Hesaplama için en az bir harcama tutarı girin.", el.inputAmount.parentElement);
      el.inputAmount.focus();
      return;
    }

    hapticTap();
    goToStep(3);
  }

  function deleteExpense(id) {
    const idx = state.expenses.findIndex(function (x) {
      return x.id === id;
    });
    if (idx === -1) return;
    state.expenses.splice(idx, 1);
    hapticTap();
    persistState();
    renderExpensesScreen();
    showToast("Harcama silindi, ortalama güncellendi.");
  }

  function buildSummaryText() {
    const totalCents = getTotalCents();
    const perPerson = state.peopleCount > 0 ? totalCents / 100 / state.peopleCount : 0;
    const lines = [
      "Ortak Hesap Özeti",
      "--------------------",
      "Kişi Sayısı: " + state.peopleCount,
      "Toplam Harcama: " + formatCents(totalCents),
      "Kişi Başı Ödeme: " + formatTL(perPerson),
      "",
      "Harcama Dökümü:"
    ];
    for (let i = 0; i < state.expenses.length; i++) {
      const item = state.expenses[i];
      const label = item.desc && item.desc.trim() ? item.desc.trim() : "Malzeme #" + (i + 1);
      lines.push((i + 1) + ". " + label + " — " + formatCents(item.amountCents));
    }
    return lines.join("\n");
  }

  function copySummary() {
    const text = buildSummaryText();
    hapticTap();
    if (window.AndroidBridge && typeof window.AndroidBridge.copyToClipboard === "function") {
      window.AndroidBridge.copyToClipboard(text);
      showToast("Hesap özeti panoya kopyalandı.");
      return;
    }
    if (navigator.clipboard && navigator.clipboard.writeText) {
      navigator.clipboard.writeText(text).then(
        function () {
          showToast("Hesap özeti panoya kopyalandı.");
        },
        function () {
          showToast("Kopyalama başarısız oldu.");
        }
      );
      return;
    }
    showToast("Kopyalama desteklenmiyor.");
  }

  function shareSummary() {
    const text = buildSummaryText();
    hapticTap();
    if (window.AndroidBridge && typeof window.AndroidBridge.shareText === "function") {
      window.AndroidBridge.shareText("Ortak Hesap Özeti", text);
      return;
    }
    if (navigator.share) {
      navigator.share({ title: "Ortak Hesap Özeti", text: text }).catch(function () {});
      return;
    }
    copySummary();
  }

  function resetAllAndGoHome() {
    state.step = 1;
    state.peopleCount = 0;
    state.expenses = [];
    state.nextId = 1;

    el.inputPeople.value = "";
    el.inputAmount.value = "";
    el.inputDesc.value = "";
    clearInlineError(el.peopleError);
    clearInlineError(el.expenseError);

    clearPersistedState();
    hapticTap();
    render();
    window.scrollTo({ top: 0, behavior: "smooth" });
    showToast("Görev tamamlandı. Tüm veriler temizlendi.");
    setTimeout(function () {
      try {
        el.inputPeople.focus();
      } catch (_) {
        // Yoksay
      }
    }, 150);
  }

  // Android donanım geri tuşu desteği (MainActivity tarafından çağrılır)
  window.handleAndroidBack = function () {
    if (state.step === 3) {
      goToStep(2, el.inputAmount);
      return true;
    }
    if (state.step === 2) {
      goToStep(1, el.inputPeople);
      return true;
    }
    return false;
  };

  // Olay dinleyicileri
  el.inputPeople.addEventListener("input", function () {
    const digitsOnly = el.inputPeople.value.replace(/[^0-9]/g, "");
    if (el.inputPeople.value !== digitsOnly) {
      el.inputPeople.value = digitsOnly;
    }
    clearInlineError(el.peopleError);
    updateQuickChips();
  });

  el.inputPeople.addEventListener("keydown", function (e) {
    if (e.key === "Enter") {
      e.preventDefault();
      handlePeopleSubmit();
    }
  });

  el.btnPeopleMinus.addEventListener("click", function () {
    const cur = parsePeopleCount(el.inputPeople.value);
    const next = cur > 1 ? cur - 1 : 1;
    el.inputPeople.value = String(next);
    clearInlineError(el.peopleError);
    updateQuickChips();
    hapticTap();
  });

  el.btnPeoplePlus.addEventListener("click", function () {
    const cur = parsePeopleCount(el.inputPeople.value);
    const next = cur < 9999 ? cur + 1 : 9999;
    el.inputPeople.value = String(next);
    clearInlineError(el.peopleError);
    updateQuickChips();
    hapticTap();
  });

  el.quickChips.forEach(function (chip) {
    chip.addEventListener("click", function () {
      const val = chip.getAttribute("data-people");
      el.inputPeople.value = val;
      clearInlineError(el.peopleError);
      updateQuickChips();
      hapticTap();
    });
  });

  el.btnPeopleNext.addEventListener("click", handlePeopleSubmit);

  el.btnEditPeople.addEventListener("click", function () {
    hapticTap();
    goToStep(1, el.inputPeople);
  });

  el.inputAmount.addEventListener("input", function () {
    clearInlineError(el.expenseError);
    updateLivePreview();
  });

  el.inputAmount.addEventListener("keydown", function (e) {
    if (e.key === "Enter") {
      e.preventDefault();
      handleAddContinue();
    }
  });

  el.inputDesc.addEventListener("keydown", function (e) {
    if (e.key === "Enter") {
      e.preventDefault();
      handleAddContinue();
    }
  });

  el.btnAddContinue.addEventListener("click", handleAddContinue);
  el.btnFinishExpenses.addEventListener("click", handleFinishExpenses);

  el.btnShareSummary.addEventListener("click", shareSummary);
  el.btnCopySummary.addEventListener("click", copySummary);
  el.btnBackToExpenses.addEventListener("click", function () {
    hapticTap();
    goToStep(2, el.inputAmount);
  });
  el.btnTaskComplete.addEventListener("click", resetAllAndGoHome);

  // Başlat
  loadPersistedState();
  render();
})();
