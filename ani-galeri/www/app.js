/**
 * Anı Galeri — Ana Uygulama Denetleyicisi
 */
(function () {
  'use strict';

  const Filter = window.AniFilter;
  const Storage = window.AniStorage;
  const Music = window.AniMusic;
  const Drive = window.AniDrive;
  const Exporters = window.AniExporters;

  const state = {
    photos: [],
    people: [],
    music: [],
    settings: {
      driveUrl: '',
      drivePin: '1234',
      photoQuality: 1600,
      autoSync: false,
      lastSyncAt: 0,
      driveConnected: false,
      role: 'admin',
      galleryLabel: '',
    },
    activeTab: 'gallery',
    filter: {
      mode: 'all',
      selectedPersonIds: [],
      personMatchMode: 'AND',
      query: '',
      sortBy: 'newest',
    },
    activePersonHeadingId: '',
    selectMode: false,
    selectedPhotoIds: new Set(),

    // Fotoğraf detay & pin durumu
    detailPhotoId: '',
    detailPinMode: false,
    detailShowPins: true,
    detectedFaces: [],
    pendingPinCoord: null,
    bulkTaggingMode: false,

    // Kişi düzenleme modalı
    editingPersonId: '',

    // Dışa aktarım kapsamı
    exportPhotos: [],
    exportTitle: 'Anı Galeri Albümü',
    exportFormat: 'pdf',

    // Slayt durumu
    slide: {
      open: false,
      photos: [],
      index: 0,
      playing: false,
      timer: null,
      durationMs: 4000,
      effect: 'kenburns',
      showCaptions: true,
      loop: true,
      muted: false,
      trackId: 'none',
      hudVisible: true,
    },

    // Güncelleme durumu
    updateInfo: null,
    syncing: false,
  };

  // ===========================================================================
  // NATIVE CALLBACK KÖPRÜLERİ
  // ===========================================================================
  const faceCallbacks = new Map();
  window.__onNativeFaceResult = function (reqId, jsonStr) {
    const cb = faceCallbacks.get(reqId);
    if (!cb) return;
    faceCallbacks.delete(reqId);
    try { cb(JSON.parse(jsonStr)); } catch (_) { cb({ ok: false, error: 'Yanıt çözümlenemedi.' }); }
  };

  const updateCheckCbs = new Map();
  const updateProgressCbs = new Map();
  const updateDoneCbs = new Map();
  window.__onNativeUpdateCheck = function (reqId, jsonStr) {
    const cb = updateCheckCbs.get(reqId);
    if (!cb) return;
    updateCheckCbs.delete(reqId);
    try { cb(JSON.parse(jsonStr)); } catch (_) { cb({ ok: false, error: 'Güncelleme yanıtı hatalı.' }); }
  };
  window.__onNativeUpdateProgress = function (reqId, jsonStr) {
    const cb = updateProgressCbs.get(reqId);
    if (!cb) return;
    try { cb(JSON.parse(jsonStr)); } catch (_) {}
  };
  window.__onNativeUpdateDone = function (reqId, jsonStr) {
    const cb = updateDoneCbs.get(reqId);
    if (!cb) return;
    updateDoneCbs.delete(reqId);
    updateProgressCbs.delete(reqId);
    try { cb(JSON.parse(jsonStr)); } catch (_) { cb({ ok: false, error: 'İndirme yanıtı hatalı.' }); }
  };

  // Pil dostu yaşam döngüsü: arka planda slayt ve müziği duraklat
  window.__onAppLifecycle = function (phase) {
    if (phase === 'pause') {
      if (state.slide.open && state.slide.playing) {
        pauseSlideshow();
      }
      Music.engine.stop();
    } else if (phase === 'resume') {
      refreshInstallPermissionState();
    }
  };
  document.addEventListener('visibilitychange', () => {
    if (document.hidden && state.slide.open && state.slide.playing) {
      pauseSlideshow();
      Music.engine.stop();
    }
  });

  // Android geri tuşu yönetimi
  window.handleAndroidBack = function () {
    if (state.slide.open) { closeSlideshow(); return true; }
    if (isModalOpen('pinPickerModal')) { closeModal('pinPickerModal'); return true; }
    if (isModalOpen('exportModal')) { closeModal('exportModal'); return true; }
    if (isModalOpen('personModal')) { closeModal('personModal'); return true; }
    if (isModalOpen('photoDetailModal')) { closeModal('photoDetailModal'); return true; }
    if (state.selectMode) { exitSelectMode(); return true; }
    if (state.activePersonHeadingId) { clearPersonHeading(); return true; }
    if (state.activeTab !== 'gallery') { switchTab('gallery'); return true; }
    return false;
  };

  // ===========================================================================
  // YARDIMCILAR
  // ===========================================================================
  const $ = (id) => document.getElementById(id);

  function haptic() {
    try {
      if (window.AndroidBridge && typeof window.AndroidBridge.hapticTick === 'function') {
        window.AndroidBridge.hapticTick();
      }
    } catch (_) {}
  }

  let toastTimer = null;
  function showToast(msg, ms) {
    const el = $('toast');
    if (!el) return;
    el.textContent = String(msg || '');
    el.classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => el.classList.remove('show'), ms || 2800);
  }

  function openModal(id) {
    const el = $(id);
    if (el) el.classList.add('open');
  }

  function closeModal(id) {
    const el = $(id);
    if (el) el.classList.remove('open');
  }

  function isModalOpen(id) {
    const el = $(id);
    return Boolean(el && el.classList.contains('open'));
  }

  function getPeopleMap() {
    return new Map(state.people.filter((p) => !p.deleted).map((p) => [p.id, p]));
  }

  function getActivePhotos() {
    return state.photos.filter((p) => !p.deleted);
  }

  function getActivePeople() {
    return state.people.filter((p) => !p.deleted);
  }

  function getCurrentFilteredPhotos() {
    return Filter.filterPhotos(getActivePhotos(), getActivePeople(), state.filter);
  }

  function getCaps() {
    return Filter.getRoleCapabilities(state.settings.role || 'admin');
  }

  function copyTextReliable(text, successMsg) {
    const str = String(text || '');
    if (window.AndroidBridge && typeof window.AndroidBridge.copyToClipboard === 'function') {
      try {
        window.AndroidBridge.copyToClipboard(str);
        haptic();
        showToast(successMsg || 'Panoya kopyalandı!');
        return true;
      } catch (_) {}
    }
    if (navigator.clipboard && typeof navigator.clipboard.writeText === 'function') {
      navigator.clipboard.writeText(str)
        .then(() => showToast(successMsg || 'Panoya kopyalandı!'))
        .catch(() => fallbackCopyTextarea(str, successMsg));
      return true;
    }
    return fallbackCopyTextarea(str, successMsg);
  }

  function fallbackCopyTextarea(str, successMsg) {
    try {
      const ta = document.createElement('textarea');
      ta.value = str;
      ta.style.cssText = 'position:fixed;left:-9999px;top:0;opacity:0;';
      document.body.appendChild(ta);
      ta.focus();
      ta.select();
      document.execCommand('copy');
      document.body.removeChild(ta);
      showToast(successMsg || 'Panoya kopyalandı!');
      return true;
    } catch (_) {
      showToast('Kopyalanamadı, metni seçerek kopyalayın.');
      return false;
    }
  }

  function shareTextReliable(subject, text) {
    if (window.AndroidBridge && typeof window.AndroidBridge.shareText === 'function') {
      try {
        window.AndroidBridge.shareText(subject || 'Anı Galeri', text || '');
        return;
      } catch (_) {}
    }
    if (navigator.share) {
      navigator.share({ title: subject || 'Anı Galeri', text: text || '' }).catch(() => {
        copyTextReliable(text, 'Paylaşım metni panoya kopyalandı!');
      });
      return;
    }
    copyTextReliable(text, 'Paylaşım metni panoya kopyalandı!');
  }

  function initials(name) {
    const parts = String(name || '?').trim().split(/\s+/);
    if (parts.length >= 2) return (parts[0][0] + parts[1][0]).toLocaleUpperCase('tr-TR');
    return String(name || '?').slice(0, 2).toLocaleUpperCase('tr-TR');
  }

  function slugFileName(title, ext) {
    const clean = String(title || 'ani-galeri')
      .replace(/[ğĞ]/g, 'g').replace(/[üÜ]/g, 'u').replace(/[şŞ]/g, 's')
      .replace(/[ıİ]/g, 'i').replace(/[öÖ]/g, 'o').replace(/[çÇ]/g, 'c')
      .replace(/[^a-zA-Z0-9_-]+/g, '_')
      .replace(/^_+|_+$/g, '')
      .slice(0, 48) || 'ani_galeri';
    return clean + '_' + new Date().toISOString().slice(0, 10) + '.' + ext;
  }

  // ===========================================================================
  // BAŞLATMA
  // ===========================================================================
  async function init() {
    bindEvents();
    $('appsScriptPreview').textContent = Drive.APPS_SCRIPT_CODE;

    // Native sürüm bilgisini başlığa yaz
    try {
      if (window.AndroidBridge && typeof window.AndroidBridge.getAppVersion === 'function') {
        const info = JSON.parse(window.AndroidBridge.getAppVersion());
        if (info && info.versionName) {
          $('appVersionBadge').textContent = 'v' + info.versionName;
          $('updateCurrentVer').textContent = 'v' + info.versionName;
        }
      }
    } catch (_) {}

    await reloadFromDb();
    renderAll();

    // Açılışta yalnızca 1 kez sessiz sürüm kontrolü
    setTimeout(() => checkAppUpdate(true), 2200);
  }

  async function reloadFromDb() {
    const [photos, people, music, savedSettings] = await Promise.all([
      Storage.getAll('photos'),
      Storage.getAll('people'),
      Storage.getAll('music'),
      Storage.getSetting('app_settings', null),
    ]);
    state.photos = Array.isArray(photos) ? photos : [];
    state.people = Array.isArray(people) ? people : [];
    state.music = Array.isArray(music) ? music : [];
    if (savedSettings && typeof savedSettings === 'object') {
      state.settings = Object.assign({}, state.settings, savedSettings);
    }

    $('driveUrlInput').value = state.settings.driveUrl || '';
    $('drivePinInput').value = state.settings.drivePin || '1234';
    $('photoQualitySelect').value = String(state.settings.photoQuality || 1600);
    $('autoSyncChk').checked = Boolean(state.settings.autoSync);
    if ($('inviteLabelInput') && state.settings.galleryLabel) {
      $('inviteLabelInput').value = state.settings.galleryLabel;
    }
  }

  async function saveSettings() {
    const caps = getCaps();
    if (caps.canManageInvite) {
      state.settings.driveUrl = $('driveUrlInput').value.trim();
      state.settings.drivePin = $('drivePinInput').value.trim();
      state.settings.photoQuality = Number($('photoQualitySelect').value || 1600);
      state.settings.autoSync = $('autoSyncChk').checked;
    }
    await Storage.setSetting('app_settings', state.settings);
    updateDriveStatusUi();
  }

  function applyRoleUi() {
    const caps = getCaps();
    const roleBadge = $('appRoleBadge');
    const brandTitle = $('appBrandTitle');
    if (brandTitle) {
      brandTitle.textContent = (caps.role !== 'admin' && state.settings.galleryLabel)
        ? state.settings.galleryLabel
        : 'Anı Galeri';
    }
    if (roleBadge) {
      if (caps.role === 'viewer') {
        roleBadge.textContent = '👁️ İzleyici';
        roleBadge.style.display = 'inline-flex';
      } else if (caps.role === 'contributor') {
        roleBadge.textContent = '🤝 Katılımcı';
        roleBadge.style.display = 'inline-flex';
      } else {
        roleBadge.style.display = 'none';
      }
    }

    // Ekleme & silme butonlarını role göre yönet
    $('addPhotoFab').style.display = (caps.canAdd && !state.selectMode) ? 'flex' : 'none';
    $('addPersonBtn').style.display = caps.canAdd ? 'inline-flex' : 'none';
    $('addMusicBtn').style.display = caps.canAdd ? 'inline-flex' : 'none';
    $('bulkTagBtn').style.display = caps.canEdit ? 'inline-flex' : 'none';
    $('bulkDeleteBtn').style.display = caps.canDelete ? 'inline-flex' : 'none';
  }

  // ===========================================================================
  // GENEL RENDER
  // ===========================================================================
  function renderAll() {
    const activePhotos = getActivePhotos();
    const activePeople = getActivePeople();
    $('topSummary').textContent = activePhotos.length + ' fotoğraf • ' + activePeople.length + ' kişi';

    applyRoleUi();
    renderGalleryTab();
    renderPeopleTab();
    renderShowTab();
    renderDriveTab();
    updateDriveStatusUi();
  }

  function updateDriveStatusUi() {
    const activePhotos = getActivePhotos();
    const syncedCount = activePhotos.filter((p) => p.syncStatus === 'synced' && p.driveFileId).length;
    const pendingCount = activePhotos.length - syncedCount;

    const pill = $('topSyncPill');
    const txt = $('topSyncText');
    pill.classList.remove('synced', 'pending', 'syncing');

    if (state.syncing) {
      pill.classList.add('syncing');
      txt.textContent = 'Yükleniyor...';
    } else if (!state.settings.driveUrl) {
      txt.textContent = 'Drive Kur';
    } else if (pendingCount > 0) {
      pill.classList.add('pending');
      txt.textContent = pendingCount + ' bekliyor';
    } else {
      pill.classList.add('synced');
      txt.textContent = 'Drive Güncel';
    }

    const badge = $('driveStatusBadge');
    if (badge) {
      if (!state.settings.driveUrl) {
        badge.textContent = 'Bağlı Değil';
        badge.className = 'badge-pill';
      } else if (pendingCount > 0) {
        badge.textContent = pendingCount + ' fotoğraf bekliyor';
        badge.className = 'badge-pill pending';
      } else {
        badge.textContent = 'Senkronize';
        badge.className = 'badge-pill synced';
      }
    }
  }

  // ===========================================================================
  // SEKME 1: GALERİ
  // ===========================================================================
  function renderGalleryTab() {
    const activePeople = getActivePeople();
    const peopleMap = getPeopleMap();
    const filtered = getCurrentFilteredPhotos();

    // Kişi başlık banner'ı
    const banner = $('activePersonBanner');
    if (state.activePersonHeadingId && peopleMap.has(state.activePersonHeadingId)) {
      const p = peopleMap.get(state.activePersonHeadingId);
      banner.style.display = 'flex';
      $('bannerName').textContent = p.name;
      const stats = Filter.computePeopleStats(getActivePhotos(), activePeople)
        .find((s) => s.person.id === p.id);
      $('bannerMeta').textContent = stats
        ? (stats.totalCount + ' fotoğraf (' + stats.soloCount + ' tekil, ' + stats.groupCount + ' toplu)')
        : '';
      const av = $('bannerAvatar');
      av.innerHTML = p.avatarDataUrl
        ? '<img src="' + p.avatarDataUrl + '" alt="">'
        : Exporters.escapeHtml(initials(p.name));
    } else {
      banner.style.display = 'none';
    }

    // Kişi Kesişim Çubuğu
    const intBar = $('intersectionBar');
    if (activePeople.length > 0) {
      intBar.style.display = 'block';
      const chipsWrap = $('personFilterChips');
      chipsWrap.innerHTML = '';
      activePeople
        .slice()
        .sort((a, b) => a.name.localeCompare(b.name, 'tr-TR'))
        .forEach((person) => {
          const isSel = state.filter.selectedPersonIds.includes(person.id);
          const btn = document.createElement('button');
          btn.type = 'button';
          btn.className = 'chip person-chip' + (isSel ? ' active' : '');
          btn.textContent = (isSel ? '✓ ' : '') + person.name;
          btn.addEventListener('click', () => togglePersonFilter(person.id));
          chipsWrap.appendChild(btn);
        });
      $('clearPersonFilterBtn').style.display = state.filter.selectedPersonIds.length > 0 ? 'inline-flex' : 'none';
      $('matchAndBtn').classList.toggle('active', state.filter.personMatchMode === 'AND');
      $('matchOrBtn').classList.toggle('active', state.filter.personMatchMode === 'OR');
    } else {
      intBar.style.display = 'none';
    }

    // Mod çipleri
    document.querySelectorAll('#modeChips .chip').forEach((el) => {
      el.classList.toggle('active', el.dataset.mode === state.filter.mode);
    });

    // Fotoğraf ızgarası
    const container = $('photoGridContainer');
    container.innerHTML = '';

    if (filtered.length === 0) {
      const hasAny = getActivePhotos().length > 0;
      container.innerHTML = hasAny
        ? `<div class="empty-state">
             <div class="empty-ic">🔍</div>
             <h3>Bu filtreye uyan fotoğraf yok</h3>
             <p>Farklı bir kişi, arama kelimesi veya tekil/toplu filtresi deneyin.</p>
             <button class="btn btn-outline btn-sm" id="resetFiltersBtn" type="button">Filtreleri Temizle</button>
           </div>`
        : `<div class="empty-state">
             <div class="empty-ic">📸</div>
             <h3>Anı Galeriniz Hazır</h3>
             <p>Telefonunuzdan fotoğraflar ekleyin, yüzlere dokunarak kişileri etiketleyin, Google Drive'a yedekleyin ve müzikli gösteriler veya PDF/TIFF albümler oluşturun.</p>
             <button class="btn btn-gold" id="emptyAddPhotoBtn" type="button">＋ İlk Fotoğrafları Ekle</button>
           </div>`;
      const resetBtn = $('resetFiltersBtn');
      if (resetBtn) resetBtn.addEventListener('click', resetAllFilters);
      const addBtn = $('emptyAddPhotoBtn');
      if (addBtn) addBtn.addEventListener('click', () => $('photoFileInput').click());
      return;
    }

    const grid = document.createElement('div');
    grid.className = 'photo-grid';

    filtered.forEach((photo) => {
      const card = document.createElement('div');
      const isSelected = state.selectedPhotoIds.has(photo.id);
      card.className = 'photo-card' + (isSelected ? ' selected' : '');

      const pIds = Filter.getPhotoPersonIds(photo);
      const names = pIds.map((id) => peopleMap.get(id)).filter(Boolean).map((p) => p.name);
      const syncIcon = photo.syncStatus === 'synced' && photo.driveFileId ? '☁️' : '⏳';
      const syncClass = photo.syncStatus === 'synced' && photo.driveFileId ? 'synced' : 'pending';
      const typeLabel = pIds.length >= 2 ? ('👥 ' + pIds.length) : pIds.length === 1 ? '👤 1' : '';

      card.innerHTML = `
        <div class="photo-thumb-wrap">
          <img src="${photo.thumbDataUrl || photo.dataUrl}" alt="${Exporters.escapeHtml(photo.title)}" loading="lazy">
          <div class="photo-badges">
            <div style="display:flex;gap:4px;">
              ${typeLabel ? `<span class="badge-pill gold">${typeLabel}</span>` : ''}
              ${photo.favorite ? `<span class="badge-pill gold">★</span>` : ''}
            </div>
            ${state.selectMode
              ? `<div class="select-check">${isSelected ? '✓' : ''}</div>`
              : `<span class="badge-pill ${syncClass}">${syncIcon}</span>`}
          </div>
        </div>
        <div class="photo-meta">
          <div class="photo-title">${Exporters.escapeHtml(photo.title || 'Anı Fotoğrafı')}</div>
          <div class="photo-date">${Exporters.escapeHtml(photo.dateTaken || '')}</div>
          <div class="photo-tags">
            ${names.length > 0
              ? names.slice(0, 3).map((n) => `<span class="mini-tag">${Exporters.escapeHtml(n)}</span>`).join('')
                + (names.length > 3 ? `<span class="mini-tag">+${names.length - 3}</span>` : '')
              : `<span class="mini-tag untagged">Etiketsiz</span>`}
          </div>
        </div>
      `;

      card.addEventListener('click', () => {
        haptic();
        if (state.selectMode) {
          if (state.selectedPhotoIds.has(photo.id)) state.selectedPhotoIds.delete(photo.id);
          else state.selectedPhotoIds.add(photo.id);
          updateBulkBar();
          renderGalleryTab();
        } else {
          openPhotoDetail(photo.id);
        }
      });

      grid.appendChild(card);
    });

    container.appendChild(grid);
  }

  function togglePersonFilter(personId) {
    const idx = state.filter.selectedPersonIds.indexOf(personId);
    if (idx >= 0) {
      state.filter.selectedPersonIds.splice(idx, 1);
      if (state.activePersonHeadingId === personId) state.activePersonHeadingId = '';
    } else {
      state.filter.selectedPersonIds.push(personId);
    }
    renderGalleryTab();
  }

  function resetAllFilters() {
    state.filter.mode = 'all';
    state.filter.selectedPersonIds = [];
    state.filter.query = '';
    state.activePersonHeadingId = '';
    $('searchInput').value = '';
    renderGalleryTab();
  }

  function openPersonHeading(personId) {
    state.activePersonHeadingId = personId;
    state.filter.selectedPersonIds = [personId];
    state.filter.mode = 'all';
    state.filter.personMatchMode = 'AND';
    switchTab('gallery');
    renderGalleryTab();
  }

  function clearPersonHeading() {
    state.activePersonHeadingId = '';
    state.filter.selectedPersonIds = [];
    renderGalleryTab();
  }

  function enterSelectMode() {
    state.selectMode = true;
    state.selectedPhotoIds.clear();
    updateBulkBar();
    renderGalleryTab();
  }

  function exitSelectMode() {
    state.selectMode = false;
    state.selectedPhotoIds.clear();
    updateBulkBar();
    renderGalleryTab();
  }

  function updateBulkBar() {
    const bar = $('bulkBar');
    const fab = $('addPhotoFab');
    const caps = getCaps();
    if (state.selectMode) {
      bar.classList.add('open');
      fab.style.display = 'none';
      $('bulkCountText').textContent = state.selectedPhotoIds.size + ' fotoğraf seçildi';
      $('bulkTagBtn').style.display = caps.canEdit ? 'inline-flex' : 'none';
      $('bulkDeleteBtn').style.display = caps.canDelete ? 'inline-flex' : 'none';
    } else {
      bar.classList.remove('open');
      fab.style.display = caps.canAdd ? 'flex' : 'none';
    }
  }

  // ===========================================================================
  // SEKME 2: KİŞİLER (KİŞİ BAŞLIKLARI)
  // ===========================================================================
  function renderPeopleTab() {
    const container = $('peopleGridContainer');
    container.innerHTML = '';
    const caps = getCaps();
    const stats = Filter.computePeopleStats(getActivePhotos(), getActivePeople());

    if (stats.length === 0) {
      container.innerHTML = `
        <div class="empty-state">
          <div class="empty-ic">👥</div>
          <h3>Henüz kişi eklenmedi</h3>
          <p>${caps.canAdd
            ? 'Fotoğrafları açıp yüzlere dokunarak veya yukarıdaki "+ Kişi Ekle" butonuyla kişileri oluşturun.'
            : 'Drive sekmesinden "Yeni Fotoğrafları Çek" diyerek ortak aile galerisini senkronize edin.'}</p>
        </div>`;
      return;
    }

    const grid = document.createElement('div');
    grid.className = 'people-grid';

    stats.forEach((st) => {
      const p = st.person;
      const card = document.createElement('div');
      card.className = 'person-card';

      const avatarHtml = p.avatarDataUrl
        ? `<img src="${p.avatarDataUrl}" alt="">`
        : (st.latestPhoto && st.latestPhoto.thumbDataUrl
          ? `<img src="${st.latestPhoto.thumbDataUrl}" alt="">`
          : Exporters.escapeHtml(initials(p.name)));

      card.innerHTML = `
        <div class="person-card-top">
          <div class="avatar">${avatarHtml}</div>
          <div class="person-info">
            <h3 class="person-name">${Exporters.escapeHtml(p.name)}</h3>
            <div class="person-counts">
              <strong>${st.totalCount}</strong> fotoğraf • ${st.soloCount} tekil • ${st.groupCount} toplu
            </div>
            ${p.note ? `<div class="muted" style="font-size:11.5px;margin-top:2px;">${Exporters.escapeHtml(p.note)}</div>` : ''}
          </div>
          ${caps.canEdit ? '<button class="btn btn-outline btn-sm edit-person-btn" type="button" title="Düzenle">✏️</button>' : ''}
        </div>
        ${st.coStars.length > 0
          ? `<div class="costar-row">
               <span class="muted" style="font-size:11px;align-self:center;">Birlikte:</span>
               ${st.coStars.map((cs) =>
                 `<button type="button" class="costar-pill" data-other="${cs.personId}">${Exporters.escapeHtml(cs.name)} (${cs.count})</button>`
               ).join('')}
             </div>`
          : ''}
        <div class="person-actions">
          <button class="btn btn-outline btn-sm open-album-btn" type="button">📂 Albüm</button>
          <button class="btn btn-gold btn-sm play-person-btn" type="button" ${st.totalCount === 0 ? 'disabled' : ''}>🎵 Gösteri</button>
          <button class="btn btn-sky btn-sm export-person-btn" type="button" ${st.totalCount === 0 ? 'disabled' : ''}>📦 Çıktı</button>
        </div>
      `;

      card.querySelector('.open-album-btn').addEventListener('click', () => openPersonHeading(p.id));
      const editBtn = card.querySelector('.edit-person-btn');
      if (editBtn) editBtn.addEventListener('click', () => openPersonModal(p.id));
      card.querySelector('.play-person-btn').addEventListener('click', () => {
        const list = Filter.filterPhotos(getActivePhotos(), getActivePeople(), { selectedPersonIds: [p.id] });
        launchSlideshow(list, { withMusic: true, title: p.name });
      });
      card.querySelector('.export-person-btn').addEventListener('click', () => {
        const list = Filter.filterPhotos(getActivePhotos(), getActivePeople(), { selectedPersonIds: [p.id] });
        openExportStudio(list, p.name + ' Albümü');
      });
      card.querySelectorAll('.costar-pill').forEach((btn) => {
        btn.addEventListener('click', () => {
          state.activePersonHeadingId = '';
          state.filter.selectedPersonIds = [p.id, btn.dataset.other];
          state.filter.personMatchMode = 'AND';
          state.filter.mode = 'all';
          switchTab('gallery');
          renderGalleryTab();
          showToast('Birlikte oldukları fotoğraflar filtrelendi.');
        });
      });

      grid.appendChild(card);
    });

    container.appendChild(grid);
  }

  // ===========================================================================
  // SEKME 3: GÖSTERİ & MÜZİK STÜDYOSU
  // ===========================================================================
  function renderShowTab() {
    const activePhotos = getActivePhotos();
    const activePeople = getActivePeople();
    const caps = getCaps();

    // Kaynak seçici
    const srcSel = $('showSourceSelect');
    const prevSrc = srcSel.value;
    srcSel.innerHTML = '';
    const baseOpts = [
      { v: 'all', t: 'Tüm Galeri (' + activePhotos.length + ' fotoğraf)' },
      { v: 'current', t: 'Aktif Galeri Filtresi (' + getCurrentFilteredPhotos().length + ' fotoğraf)' },
      { v: 'favorites', t: 'Sadece Favoriler (' + activePhotos.filter((p) => p.favorite).length + ' fotoğraf)' },
      { v: 'group', t: 'Toplu Fotoğraflar (' + Filter.filterPhotos(activePhotos, activePeople, { mode: 'group' }).length + ')' },
    ];
    baseOpts.forEach((o) => {
      const opt = document.createElement('option');
      opt.value = o.v;
      opt.textContent = o.t;
      srcSel.appendChild(opt);
    });
    Filter.computePeopleStats(activePhotos, activePeople).forEach((st) => {
      if (st.totalCount === 0) return;
      const opt = document.createElement('option');
      opt.value = 'person:' + st.person.id;
      opt.textContent = '👤 ' + st.person.name + ' (' + st.totalCount + ' fotoğraf)';
      srcSel.appendChild(opt);
    });
    if (prevSrc && Array.from(srcSel.options).some((o) => o.value === prevSrc)) {
      srcSel.value = prevSrc;
    }

    // Müzik seçiciler (Gösteri + Video Dışa Aktarım)
    populateTrackSelect($('showTrackSelect'));
    populateTrackSelect($('videoTrackSelect'));

    // Özel müzik listesi
    const mContainer = $('musicListContainer');
    const activeMusic = state.music.filter((m) => !m.deleted);
    if (activeMusic.length === 0) {
      mContainer.innerHTML = '<div class="muted" style="font-size:12.5px;">Henüz özel MP3 eklenmedi. Dahili 4 fon müziğini hemen kullanabilirsiniz.</div>';
    } else {
      mContainer.innerHTML = '';
      activeMusic.forEach((m) => {
        const row = document.createElement('div');
        row.style.cssText = 'display:flex;align-items:center;justify-content:space-between;gap:8px;padding:8px 10px;background:var(--bg-elev);border:1px solid var(--border);border-radius:10px;margin-bottom:6px;';
        row.innerHTML = `
          <div style="min-width:0;">
            <div style="font-weight:700;font-size:13px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">🎵 ${Exporters.escapeHtml(m.name)}</div>
            <div class="muted" style="font-size:11px;">${Storage.formatBytes(m.sizeBytes)} • ${m.driveFileId ? '☁️ Drive\'da' : '⏳ Yerel'}</div>
          </div>
          ${caps.canDelete ? '<button class="btn btn-danger btn-sm" type="button">Sil</button>' : ''}
        `;
        const delBtn = row.querySelector('button');
        if (delBtn) {
          delBtn.addEventListener('click', async () => {
            m.deleted = true;
            m.updatedAt = Date.now();
            await Storage.putItem('music', m);
            renderShowTab();
            showToast('Müzik listeden kaldırıldı.');
          });
        }
        mContainer.appendChild(row);
      });
    }
  }

  function populateTrackSelect(sel) {
    if (!sel) return;
    const prev = sel.value;
    sel.innerHTML = '';
    const noneOpt = document.createElement('option');
    noneOpt.value = 'none';
    noneOpt.textContent = '🔇 Müziksiz (Sessiz)';
    sel.appendChild(noneOpt);

    Music.BUILTIN_TRACKS.forEach((t) => {
      const opt = document.createElement('option');
      opt.value = t.id;
      opt.textContent = '🎹 ' + t.name;
      sel.appendChild(opt);
    });

    state.music.filter((m) => !m.deleted && m.dataUrl).forEach((m) => {
      const opt = document.createElement('option');
      opt.value = m.id;
      opt.textContent = '🎵 ' + m.name + ' (Benim Müziğim)';
      sel.appendChild(opt);
    });

    if (prev && Array.from(sel.options).some((o) => o.value === prev)) {
      sel.value = prev;
    } else {
      sel.value = 'builtin:piano';
    }
  }

  function getSelectedShowPhotos() {
    const val = $('showSourceSelect').value;
    const activePhotos = getActivePhotos();
    const activePeople = getActivePeople();
    let list = [];
    let title = 'Anı Galeri';
    if (val === 'all') {
      list = Filter.filterPhotos(activePhotos, activePeople, { sortBy: 'newest' });
    } else if (val === 'current') {
      list = getCurrentFilteredPhotos();
      title = 'Filtreli Albüm';
    } else if (val === 'favorites') {
      list = Filter.filterPhotos(activePhotos, activePeople, { mode: 'favorites' });
      title = 'Favori Anılar';
    } else if (val === 'group') {
      list = Filter.filterPhotos(activePhotos, activePeople, { mode: 'group' });
      title = 'Toplu Anılar';
    } else if (val.startsWith('person:')) {
      const pid = val.slice(7);
      const p = getPeopleMap().get(pid);
      title = p ? p.name : 'Kişi Albümü';
      list = Filter.filterPhotos(activePhotos, activePeople, { selectedPersonIds: [pid] });
    }
    if ($('showOrderSelect').value === 'shuffle') {
      list = list.slice().sort(() => Math.random() - 0.5);
    }
    return { list, title };
  }

  // ===========================================================================
  // TAM EKRAN SLAYT & MÜZİKLİ GÖSTERİ OYNATICI
  // ===========================================================================
  function launchSlideshow(photos, opts) {
    if (!photos || photos.length === 0) {
      showToast('Gösteri için en az 1 fotoğraf gereklidir.');
      return;
    }
    const cfg = opts || {};
    const withMusic = cfg.withMusic !== undefined ? cfg.withMusic : ($('showModeSelect').value === 'music');
    const chosenTrack = cfg.trackId || (withMusic ? ($('showTrackSelect').value || 'builtin:piano') : 'none');

    state.slide = {
      open: true,
      photos: photos.slice(),
      index: 0,
      playing: true,
      timer: null,
      durationMs: Number(cfg.durationMs || $('showDurationSelect').value || 4000),
      effect: cfg.effect || $('showEffectSelect').value || 'kenburns',
      showCaptions: cfg.showCaptions !== undefined ? cfg.showCaptions : $('showCaptionsChk').checked,
      loop: cfg.loop !== undefined ? cfg.loop : $('showLoopChk').checked,
      muted: false,
      trackId: withMusic ? (chosenTrack === 'none' ? 'builtin:piano' : chosenTrack) : 'none',
      hudVisible: true,
    };

    const overlay = $('slideshowOverlay');
    overlay.classList.add('open');
    overlay.classList.remove('hud-hidden');

    if (window.AndroidBridge) {
      try {
        window.AndroidBridge.setKeepScreenOn(true);
        window.AndroidBridge.setImmersiveMode(true);
      } catch (_) {}
    }

    if (state.slide.trackId && state.slide.trackId !== 'none') {
      Music.engine.setMuted(false);
      Music.engine.start(state.slide.trackId, state.music.filter((m) => !m.deleted));
      $('slideMuteBtn').style.display = 'inline-flex';
      $('slideMuteBtn').textContent = '🔊 Ses';
    } else {
      Music.engine.stop();
      $('slideMuteBtn').style.display = 'none';
    }

    renderSlideFrame();
    startSlideTimer();
  }

  function renderSlideFrame() {
    const s = state.slide;
    if (!s.open || s.photos.length === 0) return;
    const photo = s.photos[s.index];
    const img = $('slideImg');
    const peopleMap = getPeopleMap();
    const names = Filter.getPhotoPersonIds(photo).map((id) => peopleMap.get(id)).filter(Boolean).map((p) => p.name);

    img.style.opacity = '0';
    img.classList.remove('kenburns-active', 'polaroid-style');
    if (s.effect === 'polaroid') img.classList.add('polaroid-style');

    setTimeout(() => {
      if (!state.slide.open) return;
      img.src = photo.dataUrl || photo.thumbDataUrl;
      img.style.opacity = '1';
      if (s.effect === 'kenburns') {
        void img.offsetWidth;
        img.classList.add('kenburns-active');
      }
    }, 120);

    $('slideCounter').textContent = (s.index + 1) + ' / ' + s.photos.length;
    const cap = $('slideCaption');
    if (s.showCaptions) {
      cap.style.display = 'block';
      cap.innerHTML = `
        <h3>${Exporters.escapeHtml(photo.title || 'Anı Fotoğrafı')}${photo.dateTaken ? ' • ' + Exporters.escapeHtml(photo.dateTaken) : ''}</h3>
        <p>${names.length > 0 ? Exporters.escapeHtml(names.join(', ')) : Exporters.escapeHtml(photo.note || '')}</p>
      `;
    } else {
      cap.style.display = 'none';
    }
    $('slidePlayPauseBtn').textContent = s.playing ? '⏸ Duraklat' : '▶ Devam Et';
  }

  function startSlideTimer() {
    clearInterval(state.slide.timer);
    state.slide.playing = true;
    $('slidePlayPauseBtn').textContent = '⏸ Duraklat';
    state.slide.timer = setInterval(() => {
      if (!state.slide.open || !state.slide.playing) return;
      if (state.slide.index + 1 < state.slide.photos.length) {
        state.slide.index += 1;
        renderSlideFrame();
      } else if (state.slide.loop) {
        state.slide.index = 0;
        renderSlideFrame();
      } else {
        pauseSlideshow();
      }
    }, state.slide.durationMs);
  }

  function pauseSlideshow() {
    state.slide.playing = false;
    clearInterval(state.slide.timer);
    $('slidePlayPauseBtn').textContent = '▶ Devam Et';
  }

  function closeSlideshow() {
    clearInterval(state.slide.timer);
    state.slide.open = false;
    state.slide.playing = false;
    Music.engine.stop();
    $('slideshowOverlay').classList.remove('open', 'hud-hidden');
    if (window.AndroidBridge) {
      try {
        window.AndroidBridge.setKeepScreenOn(false);
        window.AndroidBridge.setImmersiveMode(false);
      } catch (_) {}
    }
  }

  // ===========================================================================
  // FOTOĞRAF EKLEME & DETAY / YÜZ İĞNELEME MODALI
  // ===========================================================================
  async function handlePhotoFilesSelected(fileList) {
    const files = Array.from(fileList || []);
    if (files.length === 0) return;

    showToast(files.length + ' fotoğraf hazırlanıyor...');
    const maxDim = Number(state.settings.photoQuality || 1600);
    const addedIds = [];

    for (let i = 0; i < files.length; i++) {
      try {
        const processed = await Storage.processImageFile(files[i], maxDim);
        const initialPersonIds = state.activePersonHeadingId ? [state.activePersonHeadingId] : [];
        const photo = {
          id: Storage.genId('ph'),
          title: processed.title,
          note: '',
          dateTaken: processed.dateTaken,
          favorite: false,
          personIds: initialPersonIds,
          pins: [],
          width: processed.width,
          height: processed.height,
          sizeBytes: processed.sizeBytes,
          dataUrl: processed.dataUrl,
          thumbDataUrl: processed.thumbDataUrl,
          driveFileId: '',
          driveUrl: '',
          syncStatus: 'pending',
          deleted: false,
          createdAt: Date.now() + i,
          updatedAt: Date.now() + i,
        };
        await Storage.putItem('photos', photo);
        state.photos.push(photo);
        addedIds.push(photo.id);
      } catch (err) {
        console.error(err);
      }
    }

    renderAll();
    if (addedIds.length > 0) {
      showToast(addedIds.length + ' fotoğraf galeriye eklendi!');
      if (addedIds.length === 1) {
        openPhotoDetail(addedIds[0]);
      }
      if (state.settings.autoSync && state.settings.driveUrl) {
        runDriveSync(true);
      }
    }
  }

  function openPhotoDetail(photoId) {
    const photo = state.photos.find((p) => p.id === photoId);
    if (!photo) return;
    const caps = getCaps();
    state.detailPhotoId = photoId;
    state.detailPinMode = false;
    state.detailShowPins = true;
    state.detectedFaces = [];

    $('detailImg').src = photo.dataUrl || photo.thumbDataUrl;
    $('detailTitleInput').value = photo.title || '';
    $('detailDateInput').value = photo.dateTaken || '';
    $('detailNoteInput').value = photo.note || '';
    $('detailFavBtn').textContent = photo.favorite ? '★' : '☆';
    $('pinModeHint').style.display = 'none';
    $('togglePinModeBtn').textContent = '📍 Dokunarak İğnele';
    $('togglePinOverlayBtn').textContent = '👁️ Etiketler: Açık';
    $('pinStage').classList.remove('pin-mode');

    // Rol bazlı düzenleme & silme kontrolleri
    $('detectFacesBtn').style.display = caps.canEdit ? 'inline-flex' : 'none';
    $('togglePinModeBtn').style.display = caps.canEdit ? 'inline-flex' : 'none';
    $('rotatePhotoBtn').style.display = caps.canEdit ? 'inline-flex' : 'none';
    $('detailFavBtn').style.display = caps.canEdit ? 'inline-flex' : 'none';
    $('detailSaveBtn').style.display = caps.canEdit ? 'inline-flex' : 'none';
    $('detailDeleteBtn').style.display = caps.canDelete ? 'inline-flex' : 'none';
    $('quickTagPersonInput').style.display = caps.canEdit ? 'block' : 'none';
    $('quickTagAddBtn').style.display = caps.canEdit ? 'inline-flex' : 'none';
    $('detailTitleInput').readOnly = !caps.canEdit;
    $('detailDateInput').readOnly = !caps.canEdit;
    $('detailNoteInput').readOnly = !caps.canEdit;

    renderDetailPinsAndChips();
    openModal('photoDetailModal');
  }

  function renderDetailPinsAndChips() {
    const photo = state.photos.find((p) => p.id === state.detailPhotoId);
    if (!photo) return;
    const caps = getCaps();
    const stage = $('pinStage');
    const peopleMap = getPeopleMap();

    // Eski overlay'leri temizle
    stage.querySelectorAll('.pin-marker, .face-box').forEach((n) => n.remove());

    // Otomatik algılanan yüz kutuları
    state.detectedFaces.forEach((face, idx) => {
      const box = document.createElement('div');
      box.className = 'face-box';
      box.style.left = (face.x * 100) + '%';
      box.style.top = (face.y * 100) + '%';
      box.style.width = (face.w * 100) + '%';
      box.style.height = (face.h * 100) + '%';
      box.innerHTML = '<span>Bu kim?</span>';
      box.addEventListener('click', (ev) => {
        ev.stopPropagation();
        if (!caps.canEdit) return;
        state.pendingPinCoord = { x: face.x, y: face.y, w: face.w, h: face.h, faceIdx: idx };
        state.bulkTaggingMode = false;
        openPinPickerModal();
      });
      stage.appendChild(box);
    });

    // Kayıtlı pin işaretleri
    if (state.detailShowPins && Array.isArray(photo.pins)) {
      photo.pins.forEach((pin, pinIdx) => {
        const person = peopleMap.get(pin.personId);
        if (!person) return;
        const marker = document.createElement('div');
        marker.className = 'pin-marker';
        marker.style.left = (pin.x * 100) + '%';
        marker.style.top = (pin.y * 100) + '%';
        marker.innerHTML = `<div class="pin-label">${Exporters.escapeHtml(person.name)}${caps.canEdit ? ' <span style="opacity:.65;">×</span>' : ''}</div><div class="pin-dot"></div>`;
        marker.addEventListener('click', (ev) => {
          ev.stopPropagation();
          if (state.detailPinMode && caps.canEdit) {
            photo.pins.splice(pinIdx, 1);
            photo.updatedAt = Date.now();
            photo.syncStatus = 'pending';
            renderDetailPinsAndChips();
            showToast(person.name + ' iğnesi kaldırıldı.');
          } else {
            closeModal('photoDetailModal');
            openPersonHeading(person.id);
          }
        });
        stage.appendChild(marker);
      });
    }

    // Alt kişi çipleri
    const chipsWrap = $('detailPeopleChips');
    chipsWrap.innerHTML = '';
    const pIds = Filter.getPhotoPersonIds(photo);
    if (pIds.length === 0) {
      chipsWrap.innerHTML = '<span class="muted" style="font-size:12px;">' + (caps.canEdit
        ? 'Henüz kimse etiketlenmedi. Yukarıdan yüz bulun veya aşağıya isim yazın.'
        : 'Bu fotoğrafta kişi etiketi bulunmuyor.') + '</span>';
    } else {
      pIds.forEach((pid) => {
        const person = peopleMap.get(pid);
        if (!person) return;
        const chip = document.createElement('button');
        chip.type = 'button';
        chip.className = 'chip active';
        chip.textContent = caps.canEdit ? (person.name + ' ✕') : person.name;
        chip.title = caps.canEdit ? 'Etiketi kaldır' : 'Kişi albümünü aç';
        chip.addEventListener('click', () => {
          if (!caps.canEdit) {
            closeModal('photoDetailModal');
            openPersonHeading(person.id);
            return;
          }
          photo.personIds = (photo.personIds || []).filter((id) => id !== pid);
          photo.pins = (photo.pins || []).filter((pin) => pin.personId !== pid);
          photo.updatedAt = Date.now();
          photo.syncStatus = 'pending';
          renderDetailPinsAndChips();
        });
        chipsWrap.appendChild(chip);
      });
    }
  }

  async function detectFacesOnCurrentPhoto() {
    const photo = state.photos.find((p) => p.id === state.detailPhotoId);
    if (!photo || !photo.dataUrl) return;

    if (!window.AndroidBridge || typeof window.AndroidBridge.detectFacesAsync !== 'function') {
      showToast('Otomatik yüz tespiti Android APK içinde çalışır. Tarayıcıda "Dokunarak İğnele" kullanabilirsiniz.');
      togglePinMode(true);
      return;
    }

    showToast('Yüzler çevrimdışı analiz ediliyor...');
    const reqId = 'fc_' + Date.now();
    const res = await new Promise((resolve) => {
      faceCallbacks.set(reqId, resolve);
      setTimeout(() => {
        if (faceCallbacks.has(reqId)) {
          faceCallbacks.delete(reqId);
          resolve({ ok: false, error: 'Zaman aşımı.' });
        }
      }, 15000);
      window.AndroidBridge.detectFacesAsync(reqId, photo.dataUrl);
    });

    if (!res || !res.ok) {
      showToast('Yüz algılama hatası: ' + ((res && res.error) || ''));
      return;
    }

    state.detectedFaces = Array.isArray(res.faces) ? res.faces : [];
    renderDetailPinsAndChips();
    if (state.detectedFaces.length === 0) {
      showToast('Otomatik yüz bulunamadı; "Dokunarak İğnele" ile manuel etiketleyebilirsiniz.');
      togglePinMode(true);
    } else {
      showToast(state.detectedFaces.length + ' yüz bulundu! İsim atamak için çerçevelere dokunun.');
    }
  }

  function togglePinMode(forceVal) {
    state.detailPinMode = typeof forceVal === 'boolean' ? forceVal : !state.detailPinMode;
    $('pinStage').classList.toggle('pin-mode', state.detailPinMode);
    $('pinModeHint').style.display = state.detailPinMode ? 'block' : 'none';
    $('togglePinModeBtn').textContent = state.detailPinMode ? '✓ İğneleme Aktif' : '📍 Dokunarak İğnele';
  }

  function openPinPickerModal() {
    const wrap = $('pinPickerExistingChips');
    wrap.innerHTML = '';
    $('pinPickerNewName').value = '';
    const activePeople = getActivePeople().sort((a, b) => a.name.localeCompare(b.name, 'tr-TR'));
    if (activePeople.length === 0) {
      wrap.innerHTML = '<span class="muted" style="font-size:12px;">Henüz kayıtlı kişi yok; aşağıya ilk ismi yazın.</span>';
    } else {
      activePeople.forEach((p) => {
        const b = document.createElement('button');
        b.type = 'button';
        b.className = 'chip';
        b.textContent = p.name;
        b.addEventListener('click', () => assignPickedPerson(p));
        wrap.appendChild(b);
      });
    }
    openModal('pinPickerModal');
  }

  async function ensurePersonByName(rawName) {
    const clean = String(rawName || '').trim();
    if (!clean) return null;
    const norm = Filter.normalizeText(clean);
    const existing = getActivePeople().find((p) => Filter.normalizeText(p.name) === norm);
    if (existing) return existing;

    const person = {
      id: Storage.genId('per'),
      name: clean,
      note: '',
      avatarDataUrl: '',
      deleted: false,
      createdAt: Date.now(),
      updatedAt: Date.now(),
    };
    await Storage.putItem('people', person);
    state.people.push(person);
    return person;
  }

  async function assignPickedPerson(person) {
    if (!person) return;

    if (state.bulkTaggingMode) {
      const ids = Array.from(state.selectedPhotoIds);
      for (let i = 0; i < ids.length; i++) {
        const ph = state.photos.find((p) => p.id === ids[i]);
        if (!ph) continue;
        if (!Array.isArray(ph.personIds)) ph.personIds = [];
        if (!ph.personIds.includes(person.id)) ph.personIds.push(person.id);
        ph.updatedAt = Date.now();
        ph.syncStatus = 'pending';
        await Storage.putItem('photos', ph);
      }
      state.bulkTaggingMode = false;
      closeModal('pinPickerModal');
      exitSelectMode();
      renderAll();
      showToast(ids.length + ' fotoğrafa ' + person.name + ' etiketi eklendi.');
      return;
    }

    const photo = state.photos.find((p) => p.id === state.detailPhotoId);
    if (!photo) return;
    if (!Array.isArray(photo.personIds)) photo.personIds = [];
    if (!Array.isArray(photo.pins)) photo.pins = [];
    if (!photo.personIds.includes(person.id)) photo.personIds.push(person.id);

    if (state.pendingPinCoord) {
      const coord = state.pendingPinCoord;
      photo.pins = photo.pins.filter((item) => item.personId !== person.id);
      photo.pins.push({
        personId: person.id,
        x: coord.x,
        y: coord.y,
        w: coord.w || 0.18,
        h: coord.h || 0.22,
      });
      if (typeof coord.faceIdx === 'number') {
        state.detectedFaces.splice(coord.faceIdx, 1);
      }
      // Kişinin yüz avatarını otomatik kırp
      if (!person.avatarDataUrl && photo.dataUrl) {
        const av = await Storage.cropFaceAvatar(photo.dataUrl, coord);
        if (av) {
          person.avatarDataUrl = av;
          person.updatedAt = Date.now();
          await Storage.putItem('people', person);
        }
      }
      state.pendingPinCoord = null;
    }

    photo.updatedAt = Date.now();
    photo.syncStatus = 'pending';
    await Storage.putItem('photos', photo);
    closeModal('pinPickerModal');
    renderDetailPinsAndChips();
    renderAll();
    showToast(person.name + ' etiketlendi!');
  }

  // ===========================================================================
  // KİŞİ EKLE / DÜZENLE MODALI
  // ===========================================================================
  function openPersonModal(personId) {
    const caps = getCaps();
    if (!caps.canEdit) return;
    state.editingPersonId = personId || '';
    const p = personId ? getPeopleMap().get(personId) : null;
    $('personModalTitle').textContent = p ? '✏️ Kişiyi Düzenle' : '👤 Yeni Kişi Ekle';
    $('personNameInput').value = p ? p.name : '';
    $('personNoteInput').value = p ? (p.note || '') : '';
    $('personDeleteBtn').style.display = (p && caps.canDelete) ? 'inline-flex' : 'none';
    openModal('personModal');
  }

  // ===========================================================================
  // BİRLEŞİK ÇIKTI STÜDYOSU (PDF / TIFF / VİDEO / HTML / POSTER)
  // ===========================================================================
  function openExportStudio(photos, defaultTitle) {
    if (!photos || photos.length === 0) {
      showToast('Çıktı alınacak fotoğraf bulunamadı.');
      return;
    }
    state.exportPhotos = photos.slice();
    state.exportTitle = defaultTitle || 'Anı Galeri Albümü';
    $('exportTitleInput').value = state.exportTitle;
    $('exportScopeText').textContent = photos.length + ' fotoğraf tek birleşik çıktıda toplanacak';
    $('exportProgressWrap').style.display = 'none';
    populateTrackSelect($('videoTrackSelect'));
    selectExportFormat(state.exportFormat || 'pdf');
    openModal('exportModal');
  }

  function selectExportFormat(fmt) {
    state.exportFormat = fmt;
    document.querySelectorAll('#exportFormatGrid .export-opt').forEach((btn) => {
      btn.classList.toggle('active', btn.dataset.fmt === fmt);
    });
    $('exportOptPdf').style.display = fmt === 'pdf' ? 'block' : 'none';
    $('exportOptTiff').style.display = fmt === 'tiff' ? 'block' : 'none';
    $('exportOptVideo').style.display = fmt === 'video' ? 'block' : 'none';
  }

  async function runExport(openShare) {
    const photos = state.exportPhotos;
    if (!photos || photos.length === 0) return;

    const title = $('exportTitleInput').value.trim() || 'Anı Galeri';
    const fmt = state.exportFormat;
    const progressWrap = $('exportProgressWrap');
    const progressText = $('exportProgressText');
    const progressBar = $('exportProgressBar');

    progressWrap.style.display = 'block';
    progressBar.style.width = '5%';
    progressText.textContent = 'Çıktı hazırlanıyor...';
    $('exportSaveBtn').disabled = true;
    $('exportShareBtn').disabled = true;

    if (window.AndroidBridge) {
      try { window.AndroidBridge.setKeepScreenOn(true); } catch (_) {}
    }

    const onProg = (msg, pct) => {
      progressText.textContent = msg;
      progressBar.style.width = Math.max(5, Math.min(100, pct || 0)) + '%';
    };

    try {
      let bytes, mimeType, fileName;

      if (fmt === 'pdf') {
        bytes = await Exporters.generatePdfAlbum(
          photos,
          getActivePeople(),
          {
            albumTitle: title,
            template: $('pdfTemplateSelect').value,
            includeCover: $('pdfCoverChk').checked,
          },
          onProg
        );
        mimeType = 'application/pdf';
        fileName = slugFileName(title, 'pdf');
      } else if (fmt === 'tiff') {
        bytes = await Exporters.generateMultiPageTiff(
          photos,
          getActivePeople(),
          {
            maxDim: Number($('tiffResSelect').value || 1050),
            includeCaptions: $('tiffCaptionChk').checked,
          },
          onProg
        );
        mimeType = 'image/tiff';
        fileName = slugFileName(title, 'tiff');
      } else if (fmt === 'video') {
        const vid = await Exporters.generateMusicalVideo(
          photos,
          getActivePeople(),
          {
            trackId: $('videoTrackSelect').value || 'builtin:piano',
            slideSec: Number($('videoSecSelect').value || 3.5),
            customMusicList: state.music.filter((m) => !m.deleted),
            showCaptions: true,
          },
          onProg
        );
        bytes = vid.bytes;
        mimeType = vid.mimeType;
        fileName = slugFileName(title, vid.ext);
      } else if (fmt === 'html') {
        onProg('Etkileşimli HTML albüm paketleniyor...', 65);
        const htmlStr = Exporters.buildStandaloneHtmlAlbum(photos, getActivePeople(), { albumTitle: title });
        bytes = Exporters.encodeUtf8Bytes(htmlStr);
        mimeType = 'text/html';
        fileName = slugFileName(title, 'html');
      } else if (fmt === 'poster') {
        bytes = await Exporters.generateCollagePoster(
          photos,
          getActivePeople(),
          { albumTitle: title },
          onProg
        );
        mimeType = 'image/png';
        fileName = slugFileName(title + '_poster', 'png');
      }

      onProg('Dosya cihaza kaydediliyor...', 98);
      const saved = await Exporters.saveExportedBytes(bytes, fileName, mimeType, {
        saveToDownloads: true,
        openShare: Boolean(openShare),
      });

      progressBar.style.width = '100%';
      progressText.textContent = 'Hazır: ' + (saved.savedLocation || fileName) + ' (' + Storage.formatBytes(bytes.length) + ')';
      showToast('Çıktı kaydedildi: ' + fileName, 3600);
    } catch (err) {
      progressText.textContent = 'Hata: ' + (err && err.message ? err.message : String(err));
      showToast('Çıktı hatası: ' + (err && err.message ? err.message : String(err)), 4000);
    } finally {
      $('exportSaveBtn').disabled = false;
      $('exportShareBtn').disabled = false;
      if (window.AndroidBridge) {
        try { window.AndroidBridge.setKeepScreenOn(false); } catch (_) {}
      }
    }
  }

  // ===========================================================================
  // SEKME 4: GOOGLE DRIVE SENKRONİZASYON, AİLE PAYLAŞIMI & GÜNCELLEYİCİ
  // ===========================================================================
  function renderDriveTab() {
    const activePhotos = getActivePhotos();
    const syncedCount = activePhotos.filter((p) => p.syncStatus === 'synced' && p.driveFileId).length;
    const caps = getCaps();

    $('statPhotos').textContent = String(activePhotos.length);
    $('statSynced').textContent = String(syncedCount);
    $('statPeople').textContent = String(getActivePeople().length);

    $('activeRolePill').textContent = caps.label;
    $('activeRolePill').className = 'badge-pill ' + (caps.role === 'admin' ? 'gold' : 'synced');

    // Yönetici / Aile üyesi kart görünürlüğü
    const isSharedMember = caps.role !== 'admin';
    $('sharedModeNotice').style.display = isSharedMember ? 'block' : 'none';
    $('invitePasteSection').style.display = isSharedMember ? 'none' : 'block';
    $('familyShareAdminCard').style.display = caps.canManageInvite ? 'block' : 'none';
    $('adminDriveSettingsCard').style.display = caps.canManageInvite ? 'block' : 'none';
    $('appsScriptWizardCard').style.display = caps.canManageInvite ? 'block' : 'none';
    $('localBackupCard').style.display = caps.canManageInvite ? 'block' : 'none';

    if (isSharedMember) {
      const galName = state.settings.galleryLabel || 'Ortak Aile Galerisi';
      const desc = caps.role === 'viewer'
        ? 'Bu telefon "' + galName + '" ortak galerisine İzleyici (Salt Okunur) olarak bağlı. Tüm fotoğrafları görebilir, müzikli slayt izleyebilir ve PDF/TIFF çıktı alabilirsiniz; yanlışlıkla silme korumalıdır.'
        : 'Bu telefon "' + galName + '" ortak galerisine Aile Katılımcısı olarak bağlı. Yeni fotoğraf ekleyip kişi etiketleyebilirsiniz; mevcut fotoğrafları silme korumalıdır.';
      $('sharedModeText').textContent = desc;
    }

    if (state.settings.lastSyncAt) {
      const dt = new Date(state.settings.lastSyncAt);
      $('lastSyncInfo').textContent = 'Son senkronizasyon: ' + dt.toLocaleString('tr-TR');
    } else {
      $('lastSyncInfo').textContent = 'Henüz Google Drive senkronizasyonu yapılmadı.';
    }
  }

  async function buildFamilyInviteCode() {
    await saveSettings();
    if (!state.settings.driveUrl || !state.settings.driveUrl.startsWith('https://script.google.com/')) {
      showToast('Önce kendi Google Apps Script Web App URL adresinizi girin.');
      return null;
    }
    if (!state.settings.drivePin) {
      showToast('Önce Güvenlik Anahtarı (PIN) belirleyin.');
      return null;
    }
    const role = $('inviteRoleSelect').value || 'contributor';
    const label = ($('inviteLabelInput').value || '').trim() || 'Aile Galerisi';
    state.settings.galleryLabel = label;
    await Storage.setSetting('app_settings', state.settings);

    const code = Filter.encodeFamilyInvite({
      driveUrl: state.settings.driveUrl,
      drivePin: state.settings.drivePin,
      role,
      label,
    });
    const roleText = Filter.getRoleCapabilities(role).label;
    const shareMsg =
      '📸 ' + label + ' — Anı Galeri Aile Daveti\n' +
      'Yetki: ' + roleText + '\n\n' +
      '1) Anı Galeri uygulamasını açıp "Drive" sekmesine girin.\n' +
      '2) Bu mesajın tamamını "Aile Davet Koduyla Bağlan" kutusuna yapıştırıp bağlanın:\n\n' +
      code;
    return { code, shareMsg, label, roleText };
  }

  async function connectWithFamilyInvite() {
    const raw = ($('inviteCodeInput').value || '').trim();
    if (!raw) {
      showToast('Önce WhatsApp\'tan gelen davet kodunu yapıştırın.');
      return;
    }
    const parsed = Filter.decodeFamilyInvite(raw);
    if (!parsed.ok) {
      showToast(parsed.error || 'Davet kodu geçersiz.', 3600);
      return;
    }
    state.settings.driveUrl = parsed.driveUrl;
    state.settings.drivePin = parsed.drivePin;
    state.settings.role = parsed.role;
    state.settings.galleryLabel = parsed.label || 'Aile Galerisi';
    state.settings.autoSync = parsed.role !== 'viewer';
    await Storage.setSetting('app_settings', state.settings);

    $('inviteCodeInput').value = '';
    $('driveUrlInput').value = parsed.driveUrl;
    $('drivePinInput').value = parsed.drivePin;
    renderAll();
    showToast('"' + state.settings.galleryLabel + '" galerisine bağlanıldı! Fotoğraflar çekiliyor...', 3200);
    await runDriveSync(false);
  }

  async function resetFamilyConnection() {
    if (!confirm('Ortak aile bağlantısı kaldırılıp Yönetici kurulum ekranına dönülsün mü? (Cihazdaki mevcut fotoğraflar silinmez)')) {
      return;
    }
    state.settings.role = 'admin';
    state.settings.driveUrl = '';
    state.settings.drivePin = '1234';
    state.settings.driveConnected = false;
    await Storage.setSetting('app_settings', state.settings);
    $('driveUrlInput').value = '';
    $('drivePinInput').value = '1234';
    renderAll();
    showToast('Bağlantı sıfırlandı. Yeni davet kodu girebilir veya kendi Drive\'ınızı kurabilirsiniz.');
  }

  async function testDriveConnection() {
    await saveSettings();
    if (!state.settings.driveUrl) {
      showToast('Önce Apps Script Web App URL adresini girin.');
      return;
    }
    showToast('Google Drive köprüsü test ediliyor...');
    const res = await Drive.pingDrive({
      scriptUrl: state.settings.driveUrl,
      pin: state.settings.drivePin,
    });
    if (res.ok) {
      state.settings.driveConnected = true;
      await Storage.setSetting('app_settings', state.settings);
      showToast('Bağlantı başarılı! Klasör: ' + (res.folderName || 'Anı Galeri') + ' (' + (res.photoCount || 0) + ' foto)', 4000);
    } else {
      showToast('Bağlantı hatası: ' + (res.error || 'Bilinmeyen hata'), 4500);
    }
    updateDriveStatusUi();
  }

  async function runDriveSync(silent) {
    if (state.syncing) return;
    await saveSettings();
    if (!state.settings.driveUrl) {
      if (!silent) {
        switchTab('drive');
        showToast('Önce 1 dakikalık Drive köprüsünü kurun veya Aile Davet Kodu yapıştırın.');
      }
      return;
    }

    state.syncing = true;
    updateDriveStatusUi();
    $('syncProgressWrap').style.display = 'block';
    $('syncProgressBar').style.width = '5%';
    $('syncProgressText').textContent = 'Google Drive ile eşitleniyor...';
    if ($('syncNowBtn')) $('syncNowBtn').disabled = true;
    if ($('sharedSyncNowBtn')) $('sharedSyncNowBtn').disabled = true;

    try {
      const res = await Drive.syncAll(
        {
          scriptUrl: state.settings.driveUrl,
          pin: state.settings.drivePin,
          role: state.settings.role || 'admin',
        },
        state,
        Storage,
        (msg, pct) => {
          $('syncProgressText').textContent = msg;
          $('syncProgressBar').style.width = pct + '%';
        }
      );

      if (res.ok) {
        state.settings.lastSyncAt = res.syncedAt || Date.now();
        state.settings.driveConnected = true;
        await Storage.setSetting('app_settings', state.settings);
        await reloadFromDb();
        renderAll();
        const extraMusic = res.downloadedMusic ? (' • 🎵 ' + res.downloadedMusic + ' müzik') : '';
        showToast(
          'Drive eşitlendi! ↑' + res.uploadedPhotos + ' yüklendi, ↓' + res.downloadedPhotos + ' indirildi' + extraMusic,
          3800
        );
      } else {
        if (!silent) showToast('Senkronizasyon hatası: ' + (res.error || ''), 4500);
        $('syncProgressText').textContent = 'Hata: ' + (res.error || '');
      }
    } finally {
      state.syncing = false;
      if ($('syncNowBtn')) $('syncNowBtn').disabled = false;
      if ($('sharedSyncNowBtn')) $('sharedSyncNowBtn').disabled = false;
      updateDriveStatusUi();
    }
  }

  // ===========================================================================
  // TARAYICISIZ UYGULAMA İÇİ GÜNCELLEYİCİ
  // ===========================================================================
  function checkAppUpdate(silent) {
    if (!window.AndroidBridge || typeof window.AndroidBridge.checkUpdateAsync !== 'function') {
      if (!silent) $('updateStatusText').textContent = 'Uygulama içi güncelleyici Android APK sürümünde aktiftir.';
      return;
    }
    if (!silent) $('updateStatusText').textContent = 'GitHub Releases kontrol ediliyor...';
    const reqId = 'upd_' + Date.now();
    updateCheckCbs.set(reqId, (res) => {
      if (!res || !res.ok) {
        if (!silent) $('updateStatusText').textContent = (res && res.error) || 'Güncelleme kontrol edilemedi.';
        return;
      }
      state.updateInfo = res;
      if (res.hasUpdate) {
        $('updateStatusText').textContent = 'Yeni sürüm hazır: v' + res.latestVersion + ' (' + Storage.formatBytes(res.sizeBytes) + ')';
        $('installUpdateBtn').style.display = 'inline-flex';
        if (!silent) showToast('Yeni sürüm bulundu: v' + res.latestVersion);
      } else {
        $('updateStatusText').textContent = 'Uygulamanız güncel (v' + res.currentVersion + ').';
        $('installUpdateBtn').style.display = 'none';
      }
    });
    window.AndroidBridge.checkUpdateAsync(reqId);
  }

  function downloadAndInstallUpdate() {
    if (!state.updateInfo || !window.AndroidBridge) return;
    $('updateProgressWrap').style.display = 'block';
    $('installUpdateBtn').disabled = true;
    const reqId = 'dl_' + Date.now();
    updateProgressCbs.set(reqId, (p) => {
      $('updateProgressBar').style.width = (p.pct || 0) + '%';
      $('updateProgressLabel').textContent = (p.status || 'İndiriliyor...') + ' %' + (p.pct || 0);
    });
    updateDoneCbs.set(reqId, (res) => {
      $('installUpdateBtn').disabled = false;
      if (res && res.needsPermission) {
        $('updateStatusText').textContent = res.message || 'Kurulum izni gerekiyor.';
        $('openInstallPermBtn').style.display = 'inline-flex';
      } else if (res && res.ok) {
        $('updateStatusText').textContent = res.message || 'Kurulum başlatıldı.';
      } else {
        $('updateStatusText').textContent = (res && res.error) || 'İndirme başarısız.';
      }
    });
    window.AndroidBridge.downloadUpdateAsync(reqId, state.updateInfo.downloadUrl, state.updateInfo.assetName);
  }

  function refreshInstallPermissionState() {
    if (!window.AndroidBridge || typeof window.AndroidBridge.getAppVersion !== 'function') return;
    try {
      const info = JSON.parse(window.AndroidBridge.getAppVersion());
      if (info && info.canInstall && info.cachedApkReady) {
        $('openInstallPermBtn').style.display = 'none';
        const res = JSON.parse(window.AndroidBridge.installCachedUpdate());
        if (res && res.ok) showToast('Hazır güncelleme kurulumu başlatıldı!');
      }
    } catch (_) {}
  }

  // ===========================================================================
  // YEREL JSON YEDEKLEME
  // ===========================================================================
  async function exportLocalBackup() {
    const payload = {
      app: 'Anı Galeri',
      version: 1,
      exportedAt: new Date().toISOString(),
      people: getActivePeople(),
      photos: getActivePhotos(),
    };
    const bytes = Exporters.encodeUtf8Bytes(JSON.stringify(payload));
    const fileName = slugFileName('ani_galeri_yedek', 'json');
    await Exporters.saveExportedBytes(bytes, fileName, 'application/json', { saveToDownloads: true, openShare: false });
    showToast('Yedek kaydedildi: ' + fileName);
  }

  async function importLocalBackup(file) {
    if (!file) return;
    try {
      const text = await file.text();
      const data = JSON.parse(text);
      if (Array.isArray(data.people)) {
        for (const p of data.people) await Storage.putItem('people', p);
      }
      if (Array.isArray(data.photos)) {
        for (const ph of data.photos) await Storage.putItem('photos', ph);
      }
      await reloadFromDb();
      renderAll();
      showToast('Yedek başarıyla geri yüklendi!');
    } catch (err) {
      showToast('Yedek dosyası okunamadı.');
    }
  }

  // ===========================================================================
  // SEKME & OLAY BAĞLANTILARI
  // ===========================================================================
  function switchTab(tabName) {
    state.activeTab = tabName;
    document.querySelectorAll('.tab-panel').forEach((sec) => {
      sec.classList.toggle('active', sec.id === 'tab-' + tabName);
    });
    document.querySelectorAll('.nav-item').forEach((btn) => {
      btn.classList.toggle('active', btn.dataset.tab === tabName);
    });
    if (tabName === 'show') renderShowTab();
    if (tabName === 'drive') renderDriveTab();
    if (tabName === 'people') renderPeopleTab();
  }

  function bindEvents() {
    // Alt sekmeler
    document.querySelectorAll('.nav-item').forEach((btn) => {
      btn.addEventListener('click', () => {
        haptic();
        switchTab(btn.dataset.tab);
      });
    });

    // Üst Drive butonu
    $('topSyncPill').addEventListener('click', () => {
      if (!state.settings.driveUrl) switchTab('drive');
      else runDriveSync(false);
    });

    // Fotoğraf ekleme
    $('addPhotoFab').addEventListener('click', () => {
      haptic();
      $('photoFileInput').value = '';
      $('photoFileInput').click();
    });
    $('photoFileInput').addEventListener('change', (ev) => handlePhotoFilesSelected(ev.target.files));

    // Arama & Sıralama & Filtre
    $('searchInput').addEventListener('input', (ev) => {
      state.filter.query = ev.target.value;
      renderGalleryTab();
    });
    $('sortSelect').addEventListener('change', (ev) => {
      state.filter.sortBy = ev.target.value;
      renderGalleryTab();
    });
    document.querySelectorAll('#modeChips .chip').forEach((chip) => {
      chip.addEventListener('click', () => {
        state.filter.mode = chip.dataset.mode;
        renderGalleryTab();
      });
    });
    $('matchAndBtn').addEventListener('click', () => {
      state.filter.personMatchMode = 'AND';
      renderGalleryTab();
    });
    $('matchOrBtn').addEventListener('click', () => {
      state.filter.personMatchMode = 'OR';
      renderGalleryTab();
    });
    $('clearPersonFilterBtn').addEventListener('click', () => {
      state.filter.selectedPersonIds = [];
      state.activePersonHeadingId = '';
      renderGalleryTab();
    });

    // Kişi başlık banner butonları
    $('bannerCloseBtn').addEventListener('click', clearPersonHeading);
    $('bannerShowBtn').addEventListener('click', () => {
      launchSlideshow(getCurrentFilteredPhotos(), { withMusic: true });
    });
    $('bannerExportBtn').addEventListener('click', () => {
      const p = getPeopleMap().get(state.activePersonHeadingId);
      openExportStudio(getCurrentFilteredPhotos(), (p ? p.name + ' Albümü' : 'Kişi Albümü'));
    });

    // Hızlı aksiyonlar
    $('quickMusicShowBtn').addEventListener('click', () => {
      launchSlideshow(getCurrentFilteredPhotos(), { withMusic: true });
    });
    $('quickExportBtn').addEventListener('click', () => {
      const p = state.activePersonHeadingId ? getPeopleMap().get(state.activePersonHeadingId) : null;
      openExportStudio(getCurrentFilteredPhotos(), p ? p.name + ' Albümü' : 'Anı Galeri Albümü');
    });
    $('toggleSelectModeBtn').addEventListener('click', () => {
      if (state.selectMode) exitSelectMode();
      else enterSelectMode();
    });

    // Çoklu seçim çubuğu
    $('bulkCancelBtn').addEventListener('click', exitSelectMode);
    $('bulkTagBtn').addEventListener('click', () => {
      if (state.selectedPhotoIds.size === 0) return showToast('Önce fotoğraf seçin.');
      state.bulkTaggingMode = true;
      state.pendingPinCoord = null;
      openPinPickerModal();
    });
    $('bulkExportBtn').addEventListener('click', () => {
      const picked = getActivePhotos().filter((p) => state.selectedPhotoIds.has(p.id));
      openExportStudio(picked, 'Seçili Anılar (' + picked.length + ')');
    });
    $('bulkDeleteBtn').addEventListener('click', async () => {
      if (state.selectedPhotoIds.size === 0) return;
      if (!confirm(state.selectedPhotoIds.size + ' fotoğraf silinsin mi?')) return;
      for (const id of state.selectedPhotoIds) {
        const ph = state.photos.find((p) => p.id === id);
        if (ph) {
          ph.deleted = true;
          ph.updatedAt = Date.now();
          ph.syncStatus = 'pending';
          await Storage.putItem('photos', ph);
        }
      }
      exitSelectMode();
      renderAll();
      showToast('Seçili fotoğraflar silindi.');
    });

    // Fotoğraf Detay & İğneleme Modalı
    $('detailCloseBtn').addEventListener('click', () => closeModal('photoDetailModal'));
    $('detailFavBtn').addEventListener('click', async () => {
      const photo = state.photos.find((p) => p.id === state.detailPhotoId);
      if (!photo) return;
      photo.favorite = !photo.favorite;
      photo.updatedAt = Date.now();
      photo.syncStatus = 'pending';
      $('detailFavBtn').textContent = photo.favorite ? '★' : '☆';
      await Storage.putItem('photos', photo);
      renderGalleryTab();
    });
    $('detectFacesBtn').addEventListener('click', detectFacesOnCurrentPhoto);
    $('togglePinModeBtn').addEventListener('click', () => togglePinMode());
    $('togglePinOverlayBtn').addEventListener('click', () => {
      state.detailShowPins = !state.detailShowPins;
      $('togglePinOverlayBtn').textContent = state.detailShowPins ? '👁️ Etiketler: Açık' : '🙈 Etiketler: Gizli';
      renderDetailPinsAndChips();
    });
    $('pinStage').addEventListener('click', (ev) => {
      if (!state.detailPinMode) return;
      const img = $('detailImg');
      const rect = img.getBoundingClientRect();
      if (!rect.width || !rect.height) return;
      const x = Math.max(0.02, Math.min(0.98, (ev.clientX - rect.left) / rect.width));
      const y = Math.max(0.02, Math.min(0.98, (ev.clientY - rect.top) / rect.height));
      state.pendingPinCoord = { x: Number(x.toFixed(4)), y: Number(y.toFixed(4)), w: 0.18, h: 0.22 };
      state.bulkTaggingMode = false;
      openPinPickerModal();
    });
    $('rotatePhotoBtn').addEventListener('click', async () => {
      const photo = state.photos.find((p) => p.id === state.detailPhotoId);
      if (!photo || !photo.dataUrl) return;
      showToast('Döndürülüyor...');
      const rot = await Storage.rotateDataUrl90(photo.dataUrl);
      photo.dataUrl = rot.dataUrl;
      photo.thumbDataUrl = rot.thumbDataUrl;
      photo.width = rot.width;
      photo.height = rot.height;
      // Mevcut pin koordinatlarını da 90° saat yönünde döndür
      if (Array.isArray(photo.pins)) {
        photo.pins = photo.pins.map((pin) => Object.assign({}, pin, {
          x: Number((1 - pin.y).toFixed(4)),
          y: Number(pin.x.toFixed(4)),
        }));
      }
      photo.driveFileId = '';
      photo.syncStatus = 'pending';
      photo.updatedAt = Date.now();
      await Storage.putItem('photos', photo);
      $('detailImg').src = photo.dataUrl;
      state.detectedFaces = [];
      renderDetailPinsAndChips();
      renderAll();
    });
    $('quickTagAddBtn').addEventListener('click', async () => {
      const val = $('quickTagPersonInput').value.trim();
      if (!val) return;
      const person = await ensurePersonByName(val);
      const photo = state.photos.find((p) => p.id === state.detailPhotoId);
      if (person && photo) {
        if (!Array.isArray(photo.personIds)) photo.personIds = [];
        if (!photo.personIds.includes(person.id)) photo.personIds.push(person.id);
        photo.updatedAt = Date.now();
        photo.syncStatus = 'pending';
        await Storage.putItem('photos', photo);
        $('quickTagPersonInput').value = '';
        renderDetailPinsAndChips();
        renderAll();
      }
    });
    $('detailSaveBtn').addEventListener('click', async () => {
      const photo = state.photos.find((p) => p.id === state.detailPhotoId);
      if (!photo) return;
      photo.title = $('detailTitleInput').value.trim() || 'Anı Fotoğrafı';
      photo.dateTaken = $('detailDateInput').value || photo.dateTaken;
      photo.note = $('detailNoteInput').value.trim();
      photo.updatedAt = Date.now();
      photo.syncStatus = 'pending';
      await Storage.putItem('photos', photo);
      closeModal('photoDetailModal');
      renderAll();
      showToast('Fotoğraf kaydedildi.');
      if (state.settings.autoSync && state.settings.driveUrl) runDriveSync(true);
    });
    $('detailDeleteBtn').addEventListener('click', async () => {
      const photo = state.photos.find((p) => p.id === state.detailPhotoId);
      if (!photo || !confirm('Bu fotoğraf silinsin mi?')) return;
      photo.deleted = true;
      photo.updatedAt = Date.now();
      photo.syncStatus = 'pending';
      await Storage.putItem('photos', photo);
      closeModal('photoDetailModal');
      renderAll();
      showToast('Fotoğraf silindi.');
    });

    // Pin Kişi Seçici
    $('pinPickerCloseBtn').addEventListener('click', () => closeModal('pinPickerModal'));
    $('pinPickerConfirmBtn').addEventListener('click', async () => {
      const name = $('pinPickerNewName').value.trim();
      if (!name) return showToast('Bir kişi adı yazın.');
      const person = await ensurePersonByName(name);
      await assignPickedPerson(person);
    });

    // Kişi Ekle / Düzenle
    $('addPersonBtn').addEventListener('click', () => openPersonModal(''));
    $('personModalCloseBtn').addEventListener('click', () => closeModal('personModal'));
    $('personSaveBtn').addEventListener('click', async () => {
      const name = $('personNameInput').value.trim();
      const note = $('personNoteInput').value.trim();
      if (!name) return showToast('Kişi adı boş olamaz.');
      if (state.editingPersonId) {
        const p = state.people.find((item) => item.id === state.editingPersonId);
        if (p) {
          p.name = name;
          p.note = note;
          p.updatedAt = Date.now();
          await Storage.putItem('people', p);
        }
      } else {
        const p = await ensurePersonByName(name);
        if (p && note) {
          p.note = note;
          p.updatedAt = Date.now();
          await Storage.putItem('people', p);
        }
      }
      closeModal('personModal');
      renderAll();
      showToast('Kişi kaydedildi.');
    });
    $('personDeleteBtn').addEventListener('click', async () => {
      const p = state.people.find((item) => item.id === state.editingPersonId);
      if (!p || !confirm(p.name + ' kişi başlığı silinsin mi? (Fotoğraflar silinmez)')) return;
      p.deleted = true;
      p.updatedAt = Date.now();
      await Storage.putItem('people', p);
      if (state.activePersonHeadingId === p.id) state.activePersonHeadingId = '';
      state.filter.selectedPersonIds = state.filter.selectedPersonIds.filter((id) => id !== p.id);
      closeModal('personModal');
      renderAll();
      showToast('Kişi kaldırıldı.');
    });

    // Gösteri Stüdyosu & Müzik
    $('startShowBtn').addEventListener('click', () => {
      const { list, title } = getSelectedShowPhotos();
      launchSlideshow(list, { title });
    });
    $('exportShowVideoBtn').addEventListener('click', () => {
      const { list, title } = getSelectedShowPhotos();
      state.exportFormat = 'video';
      openExportStudio(list, title + ' Gösterisi');
    });
    $('addMusicBtn').addEventListener('click', () => {
      $('musicFileInput').value = '';
      $('musicFileInput').click();
    });
    $('musicFileInput').addEventListener('change', async (ev) => {
      const file = ev.target.files && ev.target.files[0];
      if (!file) return;
      try {
        showToast('Müzik ekleniyor...');
        const item = await Storage.readAudioFile(file);
        await Storage.putItem('music', item);
        state.music.push(item);
        renderShowTab();
        showToast('Müzik eklendi: ' + item.name);
      } catch (err) {
        showToast('Müzik okunamadı.');
      }
    });

    // Tam Ekran Slayt Kontrolleri
    $('slideCloseBtn').addEventListener('click', closeSlideshow);
    $('slidePlayPauseBtn').addEventListener('click', () => {
      if (state.slide.playing) pauseSlideshow();
      else startSlideTimer();
    });
    $('slidePrevBtn').addEventListener('click', () => {
      state.slide.index = (state.slide.index - 1 + state.slide.photos.length) % state.slide.photos.length;
      renderSlideFrame();
    });
    $('slideNextBtn').addEventListener('click', () => {
      state.slide.index = (state.slide.index + 1) % state.slide.photos.length;
      renderSlideFrame();
    });
    $('slideMuteBtn').addEventListener('click', () => {
      state.slide.muted = !state.slide.muted;
      Music.engine.setMuted(state.slide.muted);
      $('slideMuteBtn').textContent = state.slide.muted ? '🔇 Sessiz' : '🔊 Ses';
    });
    $('slideStage').addEventListener('click', () => {
      state.slide.hudVisible = !state.slide.hudVisible;
      $('slideshowOverlay').classList.toggle('hud-hidden', !state.slide.hudVisible);
    });

    // Çıktı Stüdyosu
    $('exportCloseBtn').addEventListener('click', () => closeModal('exportModal'));
    document.querySelectorAll('#exportFormatGrid .export-opt').forEach((btn) => {
      btn.addEventListener('click', () => selectExportFormat(btn.dataset.fmt));
    });
    $('exportSaveBtn').addEventListener('click', () => runExport(false));
    $('exportShareBtn').addEventListener('click', () => runExport(true));

    // Drive, Aile Paylaşımı & Ayarlar
    ['driveUrlInput', 'drivePinInput', 'photoQualitySelect', 'autoSyncChk'].forEach((id) => {
      $(id).addEventListener('change', saveSettings);
    });
    $('testDriveBtn').addEventListener('click', testDriveConnection);
    $('syncNowBtn').addEventListener('click', () => runDriveSync(false));
    $('sharedSyncNowBtn').addEventListener('click', () => runDriveSync(false));
    $('connectInviteBtn').addEventListener('click', connectWithFamilyInvite);
    $('resetRoleBtn').addEventListener('click', resetFamilyConnection);

    $('copyInviteBtn').addEventListener('click', async () => {
      try {
        const inv = await buildFamilyInviteCode();
        if (!inv) return;
        copyTextReliable(inv.code, 'Aile davet kodu kopyalandı! (' + inv.roleText + ')');
      } catch (err) {
        showToast(err && err.message ? err.message : 'Davet kodu oluşturulamadı.');
      }
    });
    $('shareInviteBtn').addEventListener('click', async () => {
      try {
        const inv = await buildFamilyInviteCode();
        if (!inv) return;
        shareTextReliable(inv.label + ' — Anı Galeri Daveti', inv.shareMsg);
      } catch (err) {
        showToast(err && err.message ? err.message : 'Davet kodu oluşturulamadı.');
      }
    });

    const handleCopyCodeGs = (btnEl) => {
      copyTextReliable(Drive.APPS_SCRIPT_CODE, 'Code.gs kodu panoya kopyalandı!');
      if (btnEl) {
        const orig = btnEl.textContent;
        btnEl.textContent = '✅ Kopyalandı!';
        setTimeout(() => { btnEl.textContent = orig; }, 1800);
      }
    };
    $('copyScriptBtn').addEventListener('click', () => handleCopyCodeGs($('copyScriptBtn')));
    $('copyScriptBigBtn').addEventListener('click', () => handleCopyCodeGs($('copyScriptBigBtn')));
    $('shareScriptBtn').addEventListener('click', () => {
      shareTextReliable('Anı Galeri — Code.gs (Apps Script)', Drive.APPS_SCRIPT_CODE);
    });

    // Yerel Yedek
    $('exportBackupBtn').addEventListener('click', exportLocalBackup);
    $('importBackupBtn').addEventListener('click', () => {
      $('backupFileInput').value = '';
      $('backupFileInput').click();
    });
    $('backupFileInput').addEventListener('change', (ev) => {
      importLocalBackup(ev.target.files && ev.target.files[0]);
    });

    // Güncelleme
    $('checkUpdateBtn').addEventListener('click', () => checkAppUpdate(false));
    $('installUpdateBtn').addEventListener('click', downloadAndInstallUpdate);
    $('openInstallPermBtn').addEventListener('click', () => {
      if (window.AndroidBridge && typeof window.AndroidBridge.openInstallPermission === 'function') {
        window.AndroidBridge.openInstallPermission();
      }
    });
  }

  document.addEventListener('DOMContentLoaded', init);
})();
