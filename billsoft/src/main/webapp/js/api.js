/**
 * Billsoft API Client
 * All methods return Promises. PDF downloads return blobs.
 * Multi-firm support: firmId is read from localStorage and appended to queries.
 */
const API = {
  // Keep all calls on the origin that served the application. This lets the
  // browser client work on any configured local port without a desktop shell.
  BASE_URL: window.location.origin,

  // current firm ID strictly isolated with localStorage persistence fallback for desktop
  get firmId() {
    const id = sessionStorage.getItem('currentFirmId') || localStorage.getItem('currentFirmId');
    return id ? parseInt(id, 10) : null;
  },

  set firmId(id) {
    if (id) {
      sessionStorage.setItem('currentFirmId', String(id));
      localStorage.setItem('currentFirmId', String(id));
    } else {
      sessionStorage.removeItem('currentFirmId');
      localStorage.removeItem('currentFirmId');
    }
  },

  get token() {
    return localStorage.getItem('billsoft_auth_token') || sessionStorage.getItem('billsoft_auth_token') || '';
  },

  set token(t) {
    if (t) {
      localStorage.setItem('billsoft_auth_token', t);
      sessionStorage.setItem('billsoft_auth_token', t);
    } else {
      localStorage.removeItem('billsoft_auth_token');
      sessionStorage.removeItem('billsoft_auth_token');
    }
  },

  // helper to inject firmId into query strings
  _qs(url, extraParams = {}) {
    const params = new URLSearchParams();
    const fid = this.firmId;
    if (fid) params.set('firmId', fid);
    Object.entries(extraParams).forEach(([k, v]) => {
      if (v !== undefined && v !== null && v !== '') params.set(k, v);
    });
    const q = params.toString();
    return q ? `${url}?${q}` : url;
  },

  sessionRequestsCount: 0,
  _activeOpGroup: null,

  async withOperationGroup(name, fn) {
    const prev = this._activeOpGroup;
    const id = 'grp_' + Math.random().toString(16).slice(2, 10);
    this._activeOpGroup = { id, name };
    try {
      return await fn();
    } finally {
      this._activeOpGroup = prev;
    }
  },

  async _request(url, options = {}) {
    this.sessionRequestsCount = (this.sessionRequestsCount || 0) + 1;
    window.dispatchEvent(new CustomEvent('billsoft:request', { detail: { count: this.sessionRequestsCount, url } }));
    const isFormData = options.body instanceof FormData;
    const defaultHeaders = isFormData ? {} : { 'Content-Type': 'application/json' };
    const authHeader = this.token ? { 'X-Auth-Token': this.token, 'Authorization': 'Bearer ' + this.token } : {};
    const firmHeader = this.firmId ? { 'X-Firm-Id': String(this.firmId) } : {};
    const featureToken = (typeof window !== 'undefined' && window.FeatureLock && typeof window.FeatureLock.getSessionToken === 'function')
      ? window.FeatureLock.getSessionToken()
      : null;
    const pinHeader = featureToken ? { 'X-Feature-Lock-Token': featureToken } : {};
    const traceId = (typeof window !== 'undefined' && window.__rupeeActivityRecorder)
      ? window.__rupeeActivityRecorder.newTraceId()
      : undefined;
    const traceHeader = traceId ? { 'X-Request-Id': traceId } : {};
    const opGroup = this._activeOpGroup;
    const groupHeaders = opGroup ? { 'X-Operation-Id': opGroup.id, 'X-Operation-Group': opGroup.name } : {};

    const config = {
      ...options,
      headers: { ...defaultHeaders, ...authHeader, ...firmHeader, ...pinHeader, ...traceHeader, ...groupHeaders, ...options.headers },
    };

    if (config.body && typeof config.body === 'object' && !isFormData && !(config.body instanceof Blob)) {
      config.body = JSON.stringify(config.body);
    }
    const reqMethod = (config.method || 'GET').toUpperCase();
    const startMs = (typeof performance !== 'undefined' && performance.now) ? performance.now() : Date.now();
    const timeoutController = (!config.signal && typeof AbortController !== 'undefined') ? new AbortController() : null;
    const timeoutId = timeoutController ? setTimeout(() => timeoutController.abort(), 30000) : null;
    if (timeoutController) {
      config.signal = timeoutController.signal;
    }
    let response;
    try {
      response = await fetch(`${this.BASE_URL}${url}`, config);
    } catch (netErr) {
      if (timeoutId) clearTimeout(timeoutId);
      const dur = ((typeof performance !== 'undefined' && performance.now) ? performance.now() : Date.now()) - startMs;
      const errMsg = (netErr && netErr.name === 'AbortError')
        ? 'Request timed out. Please check your connection and retry.'
        : ((netErr && netErr.message) || 'Network / Backend connection failed');
      if (typeof window !== 'undefined' && window.__rupeeActivityRecorder) {
        window.__rupeeActivityRecorder.record({
          traceId,
          category: 'REQUEST',
          component: 'ApiClient',
          operation: `${reqMethod} ${url.split('?')[0]}`,
          method: reqMethod,
          endpoint: url,
          status: 'FAILURE',
          durationMs: dur,
          errorMessage: errMsg
        });
      }
      if (netErr && netErr.name === 'AbortError') {
        const tErr = new Error(errMsg);
        tErr.isTimeout = true;
        throw tErr;
      }
      throw netErr;
    } finally {
      if (timeoutId) clearTimeout(timeoutId);
    }
    const dur = ((typeof performance !== 'undefined' && performance.now) ? performance.now() : Date.now()) - startMs;
    if (!response.ok) {
      const text = await response.text().catch(() => '');
      let errorMsg = `HTTP ${response.status}`;
      try {
        const json = JSON.parse(text);
        if (json && json.error) errorMsg = json.error;
        else if (json && json.message) errorMsg = json.message;
      } catch (e) {
        if (text && text.trim()) {
          errorMsg = text.length > 200 ? `HTTP ${response.status}` : `HTTP ${response.status}: ${text}`;
        } else if (response.status === 413) {
          errorMsg = 'File size is too large (exceeds 100MB limit).';
        }
      }
      if (typeof window !== 'undefined' && window.__rupeeActivityRecorder) {
        window.__rupeeActivityRecorder.record({
          traceId,
          category: 'REQUEST',
          component: 'ApiClient',
          operation: `${reqMethod} ${url.split('?')[0]}`,
          method: reqMethod,
          endpoint: url,
          status: response.status >= 500 ? 'FAILURE' : 'WARNING',
          httpStatus: response.status,
          durationMs: dur,
          errorMessage: errorMsg
        });
      }
      const err = new Error(errorMsg);
      err.status = response.status;
      if (response.status === 401
          && !url.includes('/api/system/developer-access')
          && !url.includes('/api/auth/login')
          && !url.includes('/api/security/feature-lock/')
          && !url.includes('/api/demo/enter')
          && !url.includes('/api/auth/remote-recovery/')
          && typeof window !== 'undefined'
          && typeof window.dispatchEvent === 'function') {
        window.dispatchEvent(new CustomEvent('billsoft:unauthorized'));
      }
      if (response.status === 403
          && (errorMsg === 'FEATURE_LOCK_EXPIRED' || errorMsg === 'FEATURE_LOCK_REQUIRED' || errorMsg === 'FEATURE_LOCK_SETUP_REQUIRED')
          && typeof window !== 'undefined'
          && window.FeatureLock) {
        if (typeof window.FeatureLock.lockAll === 'function') {
          window.FeatureLock.lockAll();
        }
        if (errorMsg === 'FEATURE_LOCK_SETUP_REQUIRED' && typeof window.FeatureLock.syncFromBackend === 'function') {
          window.FeatureLock.syncFromBackend().catch(() => {});
        }
      }
      throw err;
    }
    if (typeof window !== 'undefined' && window.__rupeeActivityRecorder) {
      window.__rupeeActivityRecorder.record({
        traceId,
        category: 'REQUEST',
        component: 'ApiClient',
        operation: `${reqMethod} ${url.split('?')[0]}`,
        method: reqMethod,
        endpoint: url,
        status: 'SUCCESS',
        httpStatus: response.status,
        durationMs: dur
      });
    }
    const respToken = response.headers && typeof response.headers.get === 'function' ? response.headers.get('X-Auth-Token') : null;
    if (respToken && respToken.trim()) {
      this.token = respToken.trim();
    }
    return response;
  },

  _inFlightRequests: new Map(),

  async _json(url, options = {}) {
    const method = (options.method || 'GET').toUpperCase();
    if (method === 'GET' && !options.skipDedupe) {
      const key = `${this.firmId || '0'}:${url}`;
      if (this._inFlightRequests.has(key)) {
        return this._inFlightRequests.get(key);
      }
      const promise = (async () => {
        try {
          const res = await this._request(url, options);
          if (res.status === 204) return null;
          const text = await res.text();
          if (!text || !text.trim()) return null;
          try {
            return JSON.parse(text);
          } catch (e) {
            return text;
          }
        } finally {
          this._inFlightRequests.delete(key);
        }
      })();
      this._inFlightRequests.set(key, promise);
      return promise;
    }

    const res = await this._request(url, options);
    if (res.status === 204) return null;
    const text = await res.text();
    if (!text || !text.trim()) return null;
    try {
      return JSON.parse(text);
    } catch (e) {
      return text;
    }
  },

  // -- Ensure there is a firm selected before operations that need it
  _ensureFirmReady() {
    if (this.firmId) return Promise.resolve(this.firmId);
    // Try to load firms and pick the first one
    return this.firm.list().then(firms => {
      if (firms && firms.length > 0) {
        this.firmId = firms[0].id;
        return this.firmId;
      }
      throw new Error("No firm configured");
    });
  },

  _downloadBlob(blob, filename) {
    if (!blob) return;
    try {
      const url = window.URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.style.display = 'none';
      a.href = url;
      a.download = filename || 'download.json';
      document.body.appendChild(a);
      a.click();
      // Keep object URL alive for 2 minutes to prevent premature invalidation
      setTimeout(() => {
        try {
          if (a.parentNode) a.parentNode.removeChild(a);
          window.URL.revokeObjectURL(url);
        } catch (_) { }
      }, 120000);
    } catch (e) {
      console.error('Failed to trigger blob download:', e);
    }
  },

  // ── Customers ──
  customers: {
    list: (firmIdOverride) => {
      return API._ensureFirmReady().then(() => {
        const fid = firmIdOverride || API.firmId;
        const url = fid ? `/api/customers?firmId=${fid}` : '/api/customers';
        const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
        return API._json(url, { headers });
      });
    },
    search: (query, firmIdOverride) => {
      return API._ensureFirmReady().then(() => {
        const fid = firmIdOverride || API.firmId;
        const url = API._qs('/api/customers/search', { q: query || '', ...(fid ? { firmId: fid } : {}) });
        const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
        return API._json(url, { headers });
      });
    },
    get: (id) => API._json(`/api/customers/${id}`),
    create: (data, firmIdOverride) => {
      const fid = firmIdOverride || (data && data.firmId) || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._json('/api/customers', {
        method: 'POST',
        headers,
        body: { ...data, firmId: fid }
      });
    },
    update: (id, data) => API._json(`/api/customers/${id}`, { method: 'PUT', body: data }),
    delete: (id) => API._request(`/api/customers/${id}`, { method: 'DELETE' }),
    get360: (id) => API._json(`/api/customers/${id}/360`),
    outstandingInvoices: (id) => API._json(`/api/customers/${id}/outstanding-invoices`),
    payments: (id) => API._json(`/api/customers/${id}/payments`),
    settle: (id, data) => API._json(`/api/customers/${id}/settle`, { method: 'POST', body: data }),
    deletePayment: (paymentId) => API._request(`/api/customers/payments/${paymentId}`, { method: 'DELETE' }),
  },

  // ── Parties (Vendors / Suppliers) ──
  parties: {
    list: () => API._ensureFirmReady().then(() => API._json(API._qs('/api/parties'))),
    listSummaries: (page, size) => API._ensureFirmReady().then(() => API._json(API._qs('/api/parties/summaries', {
      ...(page !== undefined ? { page } : {}),
      ...(size !== undefined ? { size } : {})
    }))),
    get: (id) => API._json(`/api/parties/${id}`),
    financialSummary: (id) => API._ensureFirmReady().then(() => API._json(API._qs(`/api/parties/${id}/financial-summary`))),
    create: (data) => API._ensureFirmReady().then(() => API._json('/api/parties', {
      method: 'POST',
      body: { ...data, firmId: API.firmId || data.firmId }
    })),
    update: (id, data) => API._ensureFirmReady().then(() => API._json(`/api/parties/${id}`, {
      method: 'PUT',
      body: { ...data, firmId: API.firmId || data.firmId }
    })),
    delete: (id) => API._request(`/api/parties/${id}`, { method: 'DELETE' }),
    payments: (partyId) => API._ensureFirmReady().then(() => API._json(API._qs(`/api/parties/${partyId}/payments`))),
    unallocatedPayments: (partyId) => API._ensureFirmReady().then(() => API._json(API._qs(`/api/parties/${partyId}/unallocated-payments`))),
    recordPayment: (partyId, data) => API._ensureFirmReady().then(() => API._json(`/api/parties/${partyId}/payments`, {
      method: 'POST',
      body: { ...data, firmId: API.firmId || data.firmId }
    })),
    deletePayment: (paymentId) => API._request(`/api/parties/payments/${paymentId}`, { method: 'DELETE' }),
  },

  // ── Party Links (Shared Customer + Supplier Identity) ──
  partyLinks: {
    link: (data) => API._ensureFirmReady().then(() => API._json('/api/party-links', {
      method: 'POST',
      body: data
    })),
    unlink: (idOrData, maybeData) => API._ensureFirmReady().then(() => {
      let id = idOrData;
      let body = maybeData || {};
      if (typeof idOrData === 'object' && idOrData !== null) {
        id = idOrData.id || idOrData.linkId;
        body = idOrData;
      }
      return API._json(`/api/party-links/${id}/unlink`, {
        method: 'POST',
        body: body
      });
    }),
    search: (targetRole, q, limit, firmId) => API._ensureFirmReady().then(() => {
      const fid = firmId || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._json(API._qs('/api/party-links/search', {
        targetRole,
        ...(q ? { q } : {}),
        ...(limit ? { limit } : {}),
        ...(fid ? { firmId: fid } : {})
      }), { headers });
    }),
    updateCanonicalName: (linkId, data) => API._ensureFirmReady().then(() => API._json(`/api/party-links/${linkId}/canonical-name`, {
      method: 'PUT',
      body: typeof data === 'string' ? { canonicalName: data } : data
    })),
    getAliases: (linkId) => API._ensureFirmReady().then(() => API._json(`/api/party-links/${linkId}/aliases`)),
    addAlias: (linkId, data) => API._ensureFirmReady().then(() => API._json(`/api/party-links/${linkId}/aliases`, {
      method: 'POST',
      body: typeof data === 'string' ? { aliasValue: data } : data
    })),
    removeAlias: (linkId, aliasId, reason, actor) => API._ensureFirmReady().then(() => API._request(API._qs(`/api/party-links/${linkId}/aliases/${aliasId}`, {
      ...(reason ? { reason } : {}),
      ...(actor ? { actor } : {})
    }), { method: 'DELETE' })),
    getEvents: (linkId) => API._ensureFirmReady().then(() => API._json(`/api/party-links/${linkId}/events`)),
    checkAdminPinStatus: () => API._ensureFirmReady().then(() => API._json('/api/party-links/admin-pin/status')),
    setAdminPin: (newPin, oldPin) => API._ensureFirmReady().then(() => API._json('/api/party-links/admin-pin/set', {
      method: 'POST',
      body: { newPin, ...(oldPin ? { oldPin } : {}) }
    })),
    getByCustomer: (customerId, firmIdOverride) => API._ensureFirmReady().then(() => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      const url = fid ? API._qs(`/api/party-links/customer/${customerId}`, { firmId: fid }) : `/api/party-links/customer/${customerId}`;
      return API._json(url, { headers });
    }),
    getByParty: (partyId, firmIdOverride) => API._ensureFirmReady().then(() => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      const url = fid ? API._qs(`/api/party-links/party/${partyId}`, { firmId: fid }) : `/api/party-links/party/${partyId}`;
      return API._json(url, { headers });
    }),
    candidates: (type, query) => API._ensureFirmReady().then(() => API._json(API._qs('/api/party-links/candidates', { type, query: query || '' }))),
    map: () => API._ensureFirmReady().then(() => API._json(API._qs('/api/party-links/map'))),
    enableCustomerRole: (data) => API._ensureFirmReady().then(() => API._json('/api/party-links/enable-customer-role', {
      method: 'POST',
      body: data
    })),
    enablePartyRole: (data) => API._ensureFirmReady().then(() => API._json('/api/party-links/enable-party-role', {
      method: 'POST',
      body: data
    })),
    previewCustomerRole: (partyId, gstin, phone) => API._ensureFirmReady().then(() => API._json(API._qs('/api/party-links/preview-customer-role', {
      partyId,
      ...(gstin ? { gstin } : {}),
      ...(phone ? { phone } : {})
    }))),
    previewPartyRole: (customerId, gstin, phone) => API._ensureFirmReady().then(() => API._json(API._qs('/api/party-links/preview-party-role', {
      customerId,
      ...(gstin ? { gstin } : {}),
      ...(phone ? { phone } : {})
    }))),
    disableRole: (linkId, role, reason) => API._ensureFirmReady().then(() => API._json(`/api/party-links/${linkId}/disable-role`, {
      method: 'PUT',
      body: { role, ...(reason ? { reason } : {}) }
    })),
    reenableRole: (linkId, role) => API._ensureFirmReady().then(() => API._json(`/api/party-links/${linkId}/reenable-role`, {
      method: 'PUT',
      body: { role }
    })),
    syncProfiles: (linkId, data) => API._ensureFirmReady().then(() => API._json(`/api/party-links/${linkId}/sync`, {
      method: 'PUT',
      body: data
    })),
    unifiedStatement: (customerId, partyId, from, to) => API._ensureFirmReady().then(() => API._json(API._qs('/api/party-links/unified-statement', {
      customerId, partyId,
      ...(from ? { from } : {}),
      ...(to ? { to } : {})
    }))),
  },

  // ── Purchase Orders ──
  purchaseOrders: {
    list: (partyId, page, size) => API._ensureFirmReady().then(() => API._json(API._qs('/api/purchase-orders', {
      ...(partyId ? { partyId } : {}),
      ...(page !== undefined ? { page } : {}),
      ...(size !== undefined ? { size } : {})
    }))),
    get: (id) => API._json(`/api/purchase-orders/${id}`),
    nextNumber: () => API._ensureFirmReady().then(() => API._json(API._qs('/api/purchase-orders/next-number'))),
    create: (data) => API._ensureFirmReady().then(() => API._json('/api/purchase-orders', {
      method: 'POST',
      body: { ...data, firmId: API.firmId || data.firmId }
    })),
    duplicate: (id) => API._ensureFirmReady().then(() => API._json(`/api/purchase-orders/${id}/duplicate`, {
      method: 'POST'
    })),
    update: (id, data) => API._ensureFirmReady().then(() => API._json(`/api/purchase-orders/${id}`, {
      method: 'PUT',
      body: { ...data, firmId: API.firmId || data.firmId }
    })),
    updateStatus: (id, status) => API._ensureFirmReady().then(() => API._json(API._qs(`/api/purchase-orders/${id}/status`), {
      method: 'PATCH',
      body: { status }
    })),
    recordPayment: (id, data) => API._ensureFirmReady().then(() => API._json(API._qs(`/api/purchase-orders/${id}/payments`), {
      method: 'POST',
      body: { ...data, firmId: API.firmId }
    })),
    recordReceipt: (id, data) => API._ensureFirmReady().then(() => API._json(API._qs(`/api/purchase-orders/${id}/receipts`), {
      method: 'POST',
      body: { ...data, firmId: API.firmId }
    })),
    getReceipts: (id) => API._ensureFirmReady().then(() => API._json(API._qs(`/api/purchase-orders/${id}/receipts`))),
    adjustAdvance: (id, data) => API._ensureFirmReady().then(() => API._json(API._qs(`/api/purchase-orders/${id}/adjust-advance`), {
      method: 'POST',
      body: { ...data, firmId: API.firmId }
    })),
    unadjustPayment: (paymentId) => API._ensureFirmReady().then(() => API._json(API._qs(`/api/purchase-orders/payments/${paymentId}/unadjust`), {
      method: 'POST',
      body: { firmId: API.firmId }
    })),
    delete: (id) => API._request(`/api/purchase-orders/${id}`, { method: 'DELETE' }),
    pdfUrl: (id, options = {}) => {
      const q = typeof options === 'string' ? { format: options, size: options } : (options || {});
      return API._qs(API.BASE_URL + `/api/purchase-orders/${id}/pdf`, q);
    },
    downloadPdf: async (id, options = {}) => {
      const q = typeof options === 'string' ? { format: options, size: options } : (options || {});
      const res = await API._request(API._qs(`/api/purchase-orders/${id}/pdf`, q));
      const blob = await res.blob();
      return new Blob([blob], { type: 'application/pdf' });
    },
    pdf: (id, options = {}) => API.purchaseOrders.downloadPdf(id, options),
    createBatch: (data) => API._ensureFirmReady().then(() => API._json('/api/purchase-orders/batch', {
      method: 'POST',
      body: { ...data, firmId: API.firmId || data.firmId }
    })),
    getVendorHistory: () => API._ensureFirmReady().then(() => API._json(API._qs('/api/purchase-orders/vendor-history'))),
    batchPdfUrl: (ids) => API._qs(API.BASE_URL + `/api/purchase-orders/batch/pdf`, { ids: Array.isArray(ids) ? ids.join(',') : ids }),
    batchZipUrl: (ids) => API._qs(API.BASE_URL + `/api/purchase-orders/batch/zip`, { ids: Array.isArray(ids) ? ids.join(',') : ids }),
    downloadBatchPdf: async (ids) => {
      const res = await API._request(API._qs('/api/purchase-orders/batch/pdf', { ids: Array.isArray(ids) ? ids.join(',') : ids }));
      const blob = await res.blob();
      return new Blob([blob], { type: 'application/pdf' });
    },
    downloadBatchZip: async (ids) => {
      const res = await API._request(API._qs('/api/purchase-orders/batch/zip', { ids: Array.isArray(ids) ? ids.join(',') : ids }));
      const blob = await res.blob();
      return new Blob([blob], { type: 'application/zip' });
    }
  },

  // ── Business Letters (Letter Pad) ──
  letters: {
    list: (filters = {}) => API._ensureFirmReady().then(() => API._json(API._qs('/api/letters', filters))),
    get: (id) => API._json(`/api/letters/${id}`),
    nextNumber: () => API._ensureFirmReady().then(() => API._json(API._qs('/api/letters/next-number'))),
    create: (data) => API._ensureFirmReady().then(() => API._json('/api/letters', {
      method: 'POST',
      body: { ...data, firmId: API.firmId || data.firmId }
    })),
    update: (id, data) => API._ensureFirmReady().then(() => API._json(`/api/letters/${id}`, {
      method: 'PUT',
      body: { ...data, firmId: API.firmId || data.firmId }
    })),
    updateStatus: (id, status) => API._ensureFirmReady().then(() => API._json(API._qs(`/api/letters/${id}/status`), {
      method: 'PATCH',
      body: { status }
    })),
    delete: (id) => API._request(`/api/letters/${id}`, { method: 'DELETE' }),
    pdfUrl: (id, options = {}) => {
      const q = typeof options === 'string' ? { format: options, size: options } : (options || {});
      return API._qs(API.BASE_URL + `/api/letters/${id}/pdf`, q);
    },
    downloadPdf: async (id, options = {}) => {
      const q = typeof options === 'string' ? { format: options, size: options } : (options || {});
      const res = await API._request(API._qs(`/api/letters/${id}/pdf`, q));
      const blob = await res.blob();
      return new Blob([blob], { type: 'application/pdf' });
    }
  },

  // ── Products & Inventory ──
  products: {
    list: (params = {}, firmIdOverride) => {
      return API._ensureFirmReady().then(() => {
        const fid = firmIdOverride || (typeof params === 'object' && params && params.firmId) || API.firmId;
        const q = typeof params === 'object' && params !== null ? { ...params } : {};
        if (fid) q.firmId = fid;
        const qs = new URLSearchParams(q).toString();
        const url = qs ? `/api/products?${qs}` : '/api/products';
        const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
        return API._json(url, { headers });
      });
    },
    search: (query, firmIdOverride) => {
      return API._ensureFirmReady().then(() => {
        const fid = firmIdOverride || API.firmId;
        const url = API._qs('/api/products/search', { q: query || '', ...(fid ? { firmId: fid } : {}) });
        const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
        return API._json(url, { headers });
      });
    },
    get: (id) => API._json(`/api/products/${id}`),
    create: (data) => API._ensureFirmReady().then(() => API._json('/api/products', {
      method: 'POST',
      body: { ...data, firmId: API.firmId || data.firmId }
    })),
    update: (id, data) => API._json(`/api/products/${id}`, { method: 'PUT', body: data }),
    delete: (id) => API._request(`/api/products/${id}`, { method: 'DELETE' }),
    archive: (id, reason) => API._json(`/api/products/${id}/archive`, {
      method: 'POST',
      body: { reason: reason || 'Archived by user' }
    }),
    restore: (id) => API._json(`/api/products/${id}/restore`, { method: 'POST' }),
    snoozeStockWarning: (id, days = 7, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs(`/api/products/${id}/snooze-stock-warning`, { days, ...(fid ? { firmId: fid } : {}) }), {
        method: 'POST',
        headers
      }));
    },
    listArchived: (firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/products/archived', fid ? { firmId: fid } : {}), { headers }));
    },
    summary: () => API._ensureFirmReady().then(() => API._json(API._qs('/api/products/summary'))),
    categories: (firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/products/categories'), { headers }));
    },
    getSmartDiscovery: (days = 90, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/products/smart-discovery', { days, ...(fid ? { firmId: fid } : {}) }), { headers }));
    },
    getFavorites: (firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/products/favorites', fid ? { firmId: fid } : {}), { headers }));
    },
    toggleFavorite: (productId, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs(`/api/products/favorites/${productId}/toggle`, fid ? { firmId: fid } : {}), {
        method: 'POST',
        headers
      }));
    },
    updateFavorites: (favoriteIds = [], firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/products/favorites', fid ? { firmId: fid } : {}), {
        method: 'POST',
        headers,
        body: favoriteIds
      }));
    },
    listUnimported: () => API._ensureFirmReady().then(() => API._json(API._qs('/api/products/unimported'))),
    importToInventory: (id) => API._ensureFirmReady().then(() => API._json(`/api/products/${id}/import-to-inventory`, { method: 'POST' })),
    createBulk: (rows, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/products/bulk', { firmId: fid }), {
        method: 'POST',
        headers,
        body: rows
      }));
    },
    updateBulk: (rows, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/products/bulk', { firmId: fid }), {
        method: 'PUT',
        headers,
        body: rows
      }));
    },
    previewBulkDeletion: (productIds, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/products/bulk-deletion-preview', { firmId: fid }), {
        method: 'POST',
        headers,
        body: { productIds: productIds || [] }
      }));
    },
    archiveConflicts: (productIds, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/products/archive-conflicts', { firmId: fid }), {
        method: 'POST',
        headers,
        body: { productIds: productIds || [] }
      }));
    },
    resolveArchiveConflicts: (resolutions, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/products/resolve-archive-conflicts', { firmId: fid }), {
        method: 'POST',
        headers,
        body: { resolutions: resolutions || [] }
      }));
    },
    getEffectivePrices: (profileId, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/products/effective-prices', { profileId, firmId: fid }), { headers }));
    },
    adjustStock: (id, data) => API._json(`/api/products/${id}/adjust-stock`, { method: 'POST', body: data }),
    movements: (id, params = {}) => API._ensureFirmReady().then(() => API._json(API._qs(`/api/products/${id}/movements`, params))),
    allMovements: (params = {}) => API._ensureFirmReady().then(() => API._json(API._qs('/api/products/movements', params))),
    exportCsvUrl: (firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      return API._qs('/api/products/export/csv', fid ? { firmId: fid } : {});
    },
    exportCsv: (firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._request(API._qs('/api/products/export/csv', fid ? { firmId: fid } : {}), { headers }).then(r => r.text()));
    },
    downloadTemplateCsvUrl: () => '/api/products/template/csv',
    downloadTemplateCsv: () => API._request('/api/products/template/csv').then(r => r.text()),
    downloadTemplateXlsx: () => API._request('/api/products/template/xlsx').then(r => r.blob()),
    importCsv: (csvContent, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/products/import/csv', fid ? { firmId: fid } : {}), {
        method: 'POST',
        headers: { ...headers, 'Content-Type': 'text/plain' },
        body: csvContent
      }));
    },
    importFile: (file, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      const formData = new FormData();
      formData.append('file', file);
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/products/import/csv', fid ? { firmId: fid } : {}), {
        method: 'POST',
        headers,
        body: formData
      }));
    },
    previewFile: (file, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      const formData = new FormData();
      formData.append('file', file);
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/products/import/preview', fid ? { firmId: fid } : {}), {
        method: 'POST',
        headers,
        body: formData
      }));
    },
    previewCsv: (csvContent, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/products/import/preview', fid ? { firmId: fid } : {}), {
        method: 'POST',
        headers: { ...headers, 'Content-Type': 'text/plain' },
        body: csvContent
      }));
    },
  },

  // ── Pricing Profiles & Category Rules ──
  pricingProfiles: {
    list: (firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/pricing-profiles', { firmId: fid }), { headers }));
    },
    create: (data, firmIdOverride) => {
      const fid = firmIdOverride || (data && data.firmId) || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/pricing-profiles', { firmId: fid }), {
        method: 'POST',
        headers,
        body: { ...(data || {}), firmId: fid }
      }));
    },
    update: (id, data, firmIdOverride) => {
      const fid = firmIdOverride || (data && data.firmId) || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs(`/api/pricing-profiles/${id}`, { firmId: fid }), {
        method: 'PUT',
        headers,
        body: { ...(data || {}), firmId: fid }
      }));
    },
    delete: (id, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._request(API._qs(`/api/pricing-profiles/${id}`, { firmId: fid }), {
        method: 'DELETE',
        headers
      }));
    }
  },

  categoryPricingRules: {
    list: (firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/pricing-rules/categories', { firmId: fid }), { headers }));
    },
    save: (rules, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/pricing-rules/categories', { firmId: fid }), {
        method: 'PUT',
        headers,
        body: rules
      }));
    }
  },

  // ── Invoices ──
  invoices: {
    list: (page = 0, size = 50) => API._ensureFirmReady().then(() => API._json(API._qs('/api/invoices', { page, size }))),
    listEstimates: (page = 0, size = 50) => API._ensureFirmReady().then(() => API._json(API._qs('/api/invoices/estimates', { page, size }))),
    listFinal: (page = 0, size = 50) => API._ensureFirmReady().then(() => API._json(API._qs('/api/invoices/final', { page, size }))),
    get: (id) => API._json(`/api/invoices/${id}`),
    create: (data, firmIdOverride) => {
      const fid = firmIdOverride || (data && data.firmId) || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._json('/api/invoices', {
        method: 'POST',
        headers,
        body: { ...(data || {}), firmId: fid }
      });
    },
    createEstimate: (data, firmIdOverride) => {
      const fid = firmIdOverride || (data && data.firmId) || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._json('/api/invoices/estimate', {
        method: 'POST',
        headers,
        body: { ...(data || {}), firmId: fid }
      });
    },
    preview: (data, firmIdOverride) => {
      const fid = firmIdOverride || (data && data.firmId) || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._json('/api/invoices/preview', {
        method: 'POST',
        headers,
        body: { ...(data || {}), firmId: fid }
      });
    },
    update: (id, data, firmIdOverride) => {
      const fid = firmIdOverride || (data && data.firmId) || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._json(`/api/invoices/${id}`, {
        method: 'PUT',
        headers,
        body: { ...(data || {}), firmId: fid }
      });
    },
    delete: (id) => API._request(`/api/invoices/${id}`, { method: 'DELETE' }),
    markPaid: (id, paid) => API._json(`/api/invoices/${id}/paid?paid=${paid}`, { method: 'PUT' }),
    updateStatus: (id, status) => API._json(`/api/invoices/${id}/status?status=${status}`, { method: 'PUT' }),
    recordPayment: (id, data, firmIdOverride) => {
      const fid = firmIdOverride || (data && data.firmId) || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._json(`/api/invoices/${id}/payments`, {
        method: 'POST',
        headers,
        body: { ...(data || {}), firmId: fid }
      });
    },
    getPayments: (id, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._json(`/api/invoices/${id}/payments`, { headers });
    },
    convertEstimate: (id, data, firmIdOverride) => {
      const fid = firmIdOverride || (data && data.firmId) || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._json(`/api/invoices/convert/${id}`, {
        method: 'POST',
        headers,
        body: { ...(data || {}), firmId: fid }
      });
    },
    getLinkedInvoice: (id) => API._json(`/api/invoices/${id}/linked-invoice`),
    migrationPreview: (id, targetFirmId) => API._json(`/api/invoices/${id}/migration-preview?targetFirmId=${targetFirmId}`),
    migrate: (id, data) => API._json(`/api/invoices/${id}/migrate`, {
      method: 'POST',
      body: data
    }),
    revertMigration: (id) => API._json(`/api/invoices/${id}/revert-migration`, {
      method: 'POST'
    }),
    migrationHistory: (id) => API._json(`/api/invoices/${id}/migration-history`),
    nextInvoiceNumber: (firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const url = fid ? `/api/invoices/next-invoice-number?firmId=${fid}` : '/api/invoices/next-invoice-number';
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._json(url, { headers });
    },
    nextEstimateNumber: (firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const url = fid ? `/api/invoices/next-estimate-number?firmId=${fid}` : '/api/invoices/next-estimate-number';
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._json(url, { headers });
    },
    nextNumber: (firmIdOverride) => API.invoices.nextInvoiceNumber(firmIdOverride),
    downloadPdf: async (id, optionsOrSize = 'A4') => {
      let url = `/api/invoices/${id}/pdf`;
      let fid = null;
      if (typeof optionsOrSize === 'string') {
        const cleanSize = optionsOrSize.trim();
        if (cleanSize && cleanSize !== '[object Object]') {
          url += `?size=${encodeURIComponent(cleanSize)}`;
        } else {
          url += `?size=A4`;
        }
      } else if (optionsOrSize && typeof optionsOrSize === 'object') {
        const params = new URLSearchParams();
        const fmt = (typeof optionsOrSize.format === 'string' && optionsOrSize.format && optionsOrSize.format !== '[object Object]')
          ? optionsOrSize.format.trim()
          : ((typeof optionsOrSize.size === 'string' && optionsOrSize.size && optionsOrSize.size !== '[object Object]') ? optionsOrSize.size.trim() : null);
        if (fmt) params.append('format', fmt);

        const thm = (typeof optionsOrSize.theme === 'string' && optionsOrSize.theme && optionsOrSize.theme !== '[object Object]')
          ? optionsOrSize.theme.trim()
          : null;
        if (thm) params.append('theme', thm);

        const rawCol = optionsOrSize.color || optionsOrSize.themeColor;
        const col = (typeof rawCol === 'string' && rawCol && rawCol !== '[object Object]')
          ? rawCol.trim()
          : null;
        if (col) params.append('color', col);

        fid = optionsOrSize.firmId || optionsOrSize.targetFirmId;
        if (fid) params.append('firmId', String(fid));

        const qs = params.toString();
        if (qs) url += `?${qs}`;
      }
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      const res = await API._request(url, { headers });
      if (!res.ok) {
        throw new Error(`PDF download failed with HTTP status ${res.status}`);
      }
      const blob = await res.blob();
      return new Blob([blob], { type: 'application/pdf' });
    },
    pdfUrl: (id, optionsOrSize = 'A4') => {
      let url = `/api/invoices/${id}/pdf`;
      if (typeof optionsOrSize === 'string') {
        const cleanSize = optionsOrSize.trim();
        if (cleanSize && cleanSize !== '[object Object]') {
          url += `?size=${encodeURIComponent(cleanSize)}`;
        } else {
          url += `?size=A4`;
        }
      } else if (optionsOrSize && typeof optionsOrSize === 'object') {
        const params = new URLSearchParams();
        const fmt = (typeof optionsOrSize.format === 'string' && optionsOrSize.format && optionsOrSize.format !== '[object Object]')
          ? optionsOrSize.format.trim()
          : ((typeof optionsOrSize.size === 'string' && optionsOrSize.size && optionsOrSize.size !== '[object Object]') ? optionsOrSize.size.trim() : null);
        if (fmt) params.append('format', fmt);

        const thm = (typeof optionsOrSize.theme === 'string' && optionsOrSize.theme && optionsOrSize.theme !== '[object Object]')
          ? optionsOrSize.theme.trim()
          : null;
        if (thm) params.append('theme', thm);

        const rawCol = optionsOrSize.color || optionsOrSize.themeColor;
        const col = (typeof rawCol === 'string' && rawCol && rawCol !== '[object Object]')
          ? rawCol.trim()
          : null;
        if (col) params.append('color', col);

        const qs = params.toString();
        if (qs) url += `?${qs}`;
      }
      return url;
    },
    analyticsByCustomer: (id) => API._json(`/api/invoices/analytics/customer/${id}`),
    analyticsSearch: (name) => API._json(`/api/invoices/analytics/search?name=${encodeURIComponent(name)}`),
    deletePayment: (paymentId) => API._request(`/api/invoices/payments/${paymentId}`, { method: 'DELETE' }),
  },

  // ── Sales Returns (Credit Notes) ──
  returns: {
    create: (invoiceId, data) => API._ensureFirmReady().then(() => API._json(`/api/invoices/${invoiceId}/returns`, { method: 'POST', body: { ...data, firmId: API.firmId || data.firmId } })),
    listByInvoice: (invoiceId) => API._json(`/api/invoices/${invoiceId}/returns`),
    list: () => API._ensureFirmReady().then(() => API._json(API._qs('/api/returns'))),
    get: (id) => API._json(`/api/returns/${id}`),
    downloadPdf: async (id, sizeOrOptions = 'A4') => {
      let q = {};
      let fid = null;
      if (typeof sizeOrOptions === 'string') {
        const cleanSize = sizeOrOptions.trim();
        q = { size: cleanSize || 'A4', format: cleanSize || 'A4' };
      } else if (sizeOrOptions && typeof sizeOrOptions === 'object') {
        if (sizeOrOptions.format) {
          q.format = sizeOrOptions.format;
          q.size = sizeOrOptions.format;
        } else if (sizeOrOptions.size) {
          q.size = sizeOrOptions.size;
          q.format = sizeOrOptions.size;
        }
        if (sizeOrOptions.theme) q.theme = sizeOrOptions.theme;
        if (sizeOrOptions.color) q.color = sizeOrOptions.color;
        fid = sizeOrOptions.firmId || sizeOrOptions.targetFirmId;
        if (fid) q.firmId = fid;
      }
      const qs = new URLSearchParams(q).toString();
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      const res = await API._request(`/api/returns/${id}/pdf${qs ? '?' + qs : ''}`, { headers });
      const blob = await res.blob();
      return new Blob([blob], { type: 'application/pdf' });
    },
    nextNumber: () => API._json(API._qs('/api/invoices/next-return-number')),
  },

  // ── Reminders ──
  reminders: {
    list: (firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/reminders'), { headers }));
    },
    listByFirm: (firmId) => API._json(`/api/reminders/firm/${firmId}`, { headers: { 'X-Firm-Id': String(firmId) } }),
    create: (data, firmIdOverride) => {
      const fid = firmIdOverride || (data && data.firmId) || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json('/api/reminders', { method: 'POST', headers, body: { ...data, firmId: fid } }));
    },
    update: (id, data, firmIdOverride) => {
      const fid = firmIdOverride || (data && data.firmId) || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._json(`/api/reminders/${id}`, { method: 'PUT', headers, body: data });
    },
    delete: (id, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._request(`/api/reminders/${id}`, { method: 'DELETE', headers }));
    },
    markDone: (id, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(`/api/reminders/${id}/done`, { method: 'PUT', headers }));
    },
    move: (id, status, sortOrder, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(`/api/reminders/${id}/move`, { method: 'PUT', headers, body: { status, sortOrder } }));
    },
    archive: (id, archived = true, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs(`/api/reminders/${id}/archive`, { archived }), { method: 'POST', headers }));
    },
  },

  // ── Notes ──
  notes: {
    list: (firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/notes'), { headers }));
    },
    listByFirm: (firmId) => API._json(`/api/notes/firm/${firmId}`, { headers: { 'X-Firm-Id': String(firmId) } }),
    create: (data, firmIdOverride) => {
      const fid = firmIdOverride || (data && data.firmId) || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json('/api/notes', { method: 'POST', headers, body: { ...data, firmId: fid } }));
    },
    update: (id, data, firmIdOverride) => {
      const fid = firmIdOverride || (data && data.firmId) || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._json(`/api/notes/${id}`, { method: 'PUT', headers, body: data });
    },
    delete: (id, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._request(`/api/notes/${id}`, { method: 'DELETE', headers }));
    },
  },

  // ── Planner Money (Accounts, Transactions, Transfers, Recurring, Valuations) ──
  plannerMoney: {
    accounts: (includeArchived = false, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/planner/money/accounts', { includeArchived }), { headers }));
    },
    createAccount: (data, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json('/api/planner/money/accounts', { method: 'POST', headers, body: { ...data, firmId: fid } }));
    },
    updateAccount: (id, data, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(`/api/planner/money/accounts/${id}`, { method: 'PUT', headers, body: data }));
    },
    archiveAccount: (id, archived = true, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs(`/api/planner/money/accounts/${id}/archive`, { archived }), { method: 'POST', headers }));
    },
    valuations: (accountId, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(`/api/planner/money/accounts/${accountId}/valuations`, { headers }));
    },
    recordValuation: (accountId, data, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(`/api/planner/money/accounts/${accountId}/valuations`, { method: 'POST', headers, body: data }));
    },
    transactions: (params = {}, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/planner/money/transactions', params || {}), { headers }));
    },
    createTransaction: (data, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json('/api/planner/money/transactions', { method: 'POST', headers, body: { ...data, firmId: fid } }));
    },
    updateTransaction: (id, data, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(`/api/planner/money/transactions/${id}`, { method: 'PUT', headers, body: data }));
    },
    deleteTransaction: (id, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._request(`/api/planner/money/transactions/${id}`, { method: 'DELETE', headers }));
    },
    recurring: (firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json('/api/planner/money/recurring', { headers }));
    },
    createRecurring: (data, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json('/api/planner/money/recurring', { method: 'POST', headers, body: { ...data, firmId: fid } }));
    },
    updateRecurring: (id, data, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(`/api/planner/money/recurring/${id}`, { method: 'PUT', headers, body: data }));
    },
    pauseRecurring: (id, paused = true, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs(`/api/planner/money/recurring/${id}/pause`, { paused }), { method: 'POST', headers }));
    },
    skipRecurring: (id, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(`/api/planner/money/recurring/${id}/skip`, { method: 'POST', headers }));
    },
    deleteRecurring: (id, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._request(`/api/planner/money/recurring/${id}`, { method: 'DELETE', headers }));
    },
    summary: (params = {}, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/planner/money/summary', params || {}), { headers }));
    },
    downloadStatementPdf: async (params = {}, firmIdOverride) => {
      await API._ensureFirmReady();
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      const res = await API._request(API._qs('/api/planner/money/statement/pdf', params || {}), { headers });
      const blob = await res.blob();
      return new Blob([blob], { type: 'application/pdf' });
    },
    categories: (type = null, includeArchived = false, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      const params = { includeArchived };
      if (type) params.type = type;
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/planner/money/categories', params), { headers }));
    },
    createCategory: (data, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json('/api/planner/money/categories', { method: 'POST', headers, body: data }));
    },
    renameCategory: (id, name, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(`/api/planner/money/categories/${id}`, { method: 'PUT', headers, body: { name } }));
    },
    archiveCategory: (id, archived = true, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs(`/api/planner/money/categories/${id}/archive`, { archived }), { method: 'POST', headers }));
    },
  },

  // ── Goals & Habit Tracker ──
  goals: {
    list: (firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/goals'), { headers }));
    },
    get: (id) => API._json(`/api/goals/${id}`),
    create: (data, firmIdOverride) => {
      const fid = firmIdOverride || (data && data.firmId) || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json('/api/goals', { method: 'POST', headers, body: { ...data, firmId: fid } }));
    },
    update: (id, data, firmIdOverride) => {
      const fid = firmIdOverride || (data && data.firmId) || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._json(`/api/goals/${id}`, { method: 'PUT', headers, body: data }));
    },
    pause: (id, paused = true) => API._json(API._qs(`/api/goals/${id}/pause`, { paused }), { method: 'POST' }),
    archive: (id, archived = true) => API._json(API._qs(`/api/goals/${id}/archive`, { archived }), { method: 'POST' }),
    delete: (id, firmIdOverride) => {
      const fid = firmIdOverride || API.firmId;
      const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
      return API._ensureFirmReady().then(() => API._request(`/api/goals/${id}`, { method: 'DELETE', headers }));
    },
    checkIn: (id, payload = null) => API._json(`/api/goals/${id}/check-in`, { method: 'POST', body: payload || {} }),
    getTimeline: (id) => API._json(`/api/goals/${id}/timeline`),
    increment: (id, payloadOrDelta = 1) => {
      if (typeof payloadOrDelta === 'object' && payloadOrDelta !== null) {
        return API._json(`/api/goals/${id}/increment`, { method: 'POST', body: payloadOrDelta });
      }
      return API._json(API._qs(`/api/goals/${id}/increment`, { delta: payloadOrDelta }), { method: 'POST' });
    },
    reset: (id, payload = null) => API._json(`/api/goals/${id}/reset`, { method: 'POST', body: payload || {} }),
  },

  // ── Firm (multi-row) ──
  firm: {
    list: () => API._json('/api/firm'),
    get: (id) => {
      if (id == null) return Promise.reject(new Error('firmId is required'));
      return API._json(`/api/firm/${id}`);
    },
    getCurrent: async () => {
      try {
        const fid = API.firmId;
        if (fid) {
          const f = await API.firm.get(fid);
          if (f && (f.id || f.firmName)) return f;
        }
      } catch (e) { }
      try {
        const list = await API.firm.list();
        if (Array.isArray(list) && list.length > 0) {
          if (!API.firmId) API.firmId = list[0].id;
          return list[0];
        }
      } catch (e) { }
      return { firmName: 'Our Business', phone: '' };
    },
    create: (data) => API._json('/api/firm', { method: 'POST', body: data || {} }),
    update: (id, data) => API._json(`/api/firm/${id}`, { method: 'PUT', body: data }),
    savePrintPreferences: (id, prefs) => {
      if (id == null) return Promise.reject(new Error('firmId is required'));
      return API._json(`/api/firm/${id}/print-preferences`, { method: 'PATCH', body: prefs });
    },
    delete: (id) => API._request(`/api/firm/${id}`, { method: 'DELETE' }),
  },

  // ── Analytics ──
  analytics: {
    firm: () => API._ensureFirmReady().then(() => API._json(API._qs('/api/analytics/firm'))),
    customerStats: (id) => API._ensureFirmReady().then(() => API._json(API._qs(`/api/analytics/customer/${id}`))),
    productStats: (id) => API._ensureFirmReady().then(() => API._json(API._qs(`/api/analytics/product/${id}`))),
  },

  // ── Standalone Isolated KPI Facade Layer ──
  kpis: {
    dashboard: () => API._ensureFirmReady().then(() => API._json(API._qs('/api/kpis/dashboard'))),
    customers: () => API._ensureFirmReady().then(() => API._json(API._qs('/api/kpis/customers'))),
  },

  // ── Statements ──
  statements: {
    customer: (id, from, to) => {
      return API._ensureFirmReady().then(() => API._json(API._qs(`/api/statements/customer/${id}`, { from, to })));
    },
    customerPdfUrl: (id, from, to, options = {}) => {
      return API._qs(`/api/statements/customer/${id}/pdf`, { from, to, ...options });
    },
    customerBulkZipUrl: (from, to, customerIds = []) => {
      const q = {};
      if (from) q.from = from;
      if (to) q.to = to;
      if (customerIds && customerIds.length) q.customerIds = customerIds.join(',');
      return API._qs('/api/statements/customer/bulk-zip', q);
    },
    customerPdf: async (id, from, to, options = {}) => {
      await API._ensureFirmReady();
      const res = await API._request(API._qs(`/api/statements/customer/${id}/pdf`, { from, to, ...options }));
      if (!res.ok) {
        let errMsg = `Server returned HTTP ${res.status}`;
        try {
          const errText = await res.text();
          if (errText) {
            try {
              const errJson = JSON.parse(errText);
              errMsg = errJson.error || errJson.message || errText;
            } catch (_) {
              errMsg = errText;
            }
          }
        } catch (_) { }
        throw new Error(errMsg);
      }
      const blob = await res.blob();
      return new Blob([blob], { type: 'application/pdf' });
    },
    party: (id, from, to) => {
      return API._ensureFirmReady().then(() => API._json(API._qs(`/api/statements/party/${id}`, { from, to })));
    },
    partyPdfUrl: (id, from, to, options = {}) => {
      return API._qs(`/api/statements/party/${id}/pdf`, { from, to, ...options });
    },
    partyPdf: async (id, from, to, options = {}) => {
      await API._ensureFirmReady();
      const res = await API._request(API._qs(`/api/statements/party/${id}/pdf`, { from, to, ...options }));
      if (!res.ok) {
        let errMsg = `Server returned HTTP ${res.status}`;
        try {
          const errText = await res.text();
          if (errText) {
            try {
              const errJson = JSON.parse(errText);
              errMsg = errJson.error || errJson.message || errText;
            } catch (_) {
              errMsg = errText;
            }
          }
        } catch (_) { }
        throw new Error(errMsg);
      }
      const blob = await res.blob();
      return new Blob([blob], { type: 'application/pdf' });
    },
    firm: (from, to, firmId) => {
      let fId = API.firmId;
      if (typeof firmId === 'object' && firmId !== null) {
        fId = firmId.firmId || API.firmId;
      } else if (firmId !== undefined && firmId !== null) {
        fId = firmId;
      }
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/statements/firm', { firmId: fId, from, to })));
    },
    firmPdfUrl: (from, to, firmIdOrOptions, options = {}) => {
      let fId = API.firmId;
      let opts = options;
      if (typeof firmIdOrOptions === 'object' && firmIdOrOptions !== null) {
        opts = { ...firmIdOrOptions };
        if (opts.firmId !== undefined && typeof opts.firmId !== 'object') {
          fId = opts.firmId;
        }
        delete opts.firmId;
      } else if (firmIdOrOptions !== undefined && firmIdOrOptions !== null) {
        fId = firmIdOrOptions;
      }
      return API._qs('/api/statements/firm/pdf', { firmId: fId, from, to, ...opts });
    },
    firmPdf: async (from, to, firmIdOrOptions, options = {}) => {
      let fId = API.firmId;
      let opts = options;
      if (typeof firmIdOrOptions === 'object' && firmIdOrOptions !== null) {
        opts = { ...firmIdOrOptions };
        if (opts.firmId !== undefined && typeof opts.firmId !== 'object') {
          fId = opts.firmId;
        }
        delete opts.firmId;
      } else if (firmIdOrOptions !== undefined && firmIdOrOptions !== null) {
        fId = firmIdOrOptions;
      }
      await API._ensureFirmReady();
      const res = await API._request(API._qs('/api/statements/firm/pdf', { firmId: fId, from, to, ...opts }));
      if (!res.ok) {
        let errMsg = `Server returned HTTP ${res.status}`;
        try {
          const errText = await res.text();
          if (errText) {
            try {
              const errJson = JSON.parse(errText);
              errMsg = errJson.error || errJson.message || errText;
            } catch (_) {
              errMsg = errText;
            }
          }
        } catch (_) { }
        throw new Error(errMsg);
      }
      const blob = await res.blob();
      return new Blob([blob], { type: 'application/pdf' });
    },
    forecast: (params = {}) => {
      const p = { ...params };
      const h = p.horizon || p.horizonDays || 30;
      p.horizon = h;
      p.horizonDays = h;
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/statements/forecast', p)));
    },
    forecastPdfUrl: (params = {}, options = {}) => {
      return API._qs('/api/statements/forecast/pdf', { ...params, ...options });
    },
    forecastPdf: async (params = {}, options = {}) => {
      await API._ensureFirmReady();
      const res = await API._request(API._qs('/api/statements/forecast/pdf', { ...params, ...options }));
      if (!res.ok) {
        let errMsg = `Server returned HTTP ${res.status}`;
        try {
          const errText = await res.text();
          if (errText) {
            try {
              const errJson = JSON.parse(errText);
              errMsg = errJson.error || errJson.message || errText;
            } catch (_) {
              errMsg = errText;
            }
          }
        } catch (_) { }
        throw new Error(errMsg);
      }
      const blob = await res.blob();
      return new Blob([blob], { type: 'application/pdf' });
    },
    forecastCsvUrl: (params = {}) => {
      return API._qs('/api/statements/forecast/csv', params);
    },
    forecastCsv: async (params = {}) => {
      await API._ensureFirmReady();
      const res = await API._request(API._qs('/api/statements/forecast/csv', params));
      if (!res.ok) {
        throw new Error(`Server returned HTTP ${res.status}`);
      }
      return await res.text();
    }
  },

  // ── Authentication ──
  auth: {
    status: () => API._json('/api/auth/status'),
    enable: async (password) => {
      const res = await API._json('/api/auth/enable', { method: 'POST', body: { password } });
      if (res && res.token) API.token = res.token;
      return res;
    },
    disable: async (password) => {
      const res = await API._json('/api/auth/disable', { method: 'POST', body: { password } });
      API.token = null;
      return res;
    },
    changePassword: async (oldPassword, newPassword) => {
      const res = await API._json('/api/auth/change-password', { method: 'POST', body: { oldPassword, newPassword } });
      if (res && res.token) API.token = res.token;
      return res;
    },
    login: async (firmId, password) => {
      const res = await API._json('/api/auth/login', { method: 'POST', body: { firmId, password } });
      if (res && res.token) API.token = res.token;
      return res;
    },
    resetPasswordMaster: async (masterPassword, newPassword) => {
      const res = await API._json('/api/auth/reset-password-master', { method: 'POST', body: { masterPassword, newPassword } });
      if (res && res.token) API.token = res.token;
      return res;
    }
  },

  // ── Licensing ──
  license: {
    status: () => API._json('/api/licensing/status'),
    qr: () => API._json('/api/licensing/qr'),
    checkOnline: () => API._json('/api/licensing/check-online', { method: 'POST' }),
    initTrial: () => API._json('/api/licensing/init-trial', { method: 'POST' }),
    getMessages: () => API._json('/api/licensing/messages'),
    markMessageRead: (id) => API._json(`/api/licensing/messages/${id}/read`, { method: 'POST' }),
    snoozeLicense: (duration) => API._json('/api/licensing/snooze/license', { method: 'POST', body: { duration } }),
  },

  // ─── Backup & Restore ───
  backup: {
    exportUrl: (firmId, password) => {
      const fid = firmId || API.firmId;
      let u = `${API.BASE_URL}/api/backup/export?firmId=${encodeURIComponent(fid)}`;
      if (password) u += `&masterPassword=${encodeURIComponent(password)}`;
      if (API.token) u += `&token=${encodeURIComponent(API.token)}`;
      return u;
    },
    exportAllUrl: (password) => {
      let u = `${API.BASE_URL}/api/backup/export/all`;
      const p = [];
      if (password) p.push(`masterPassword=${encodeURIComponent(password)}`);
      if (API.token) p.push(`token=${encodeURIComponent(API.token)}`);
      if (p.length > 0) u += `?${p.join('&')}`;
      return u;
    },
    exportFirm: async (firmId, password) => {
      const targetFirmId = firmId || API.firmId;
      if (!targetFirmId) throw new Error('Active firm ID is required to export firm backup');
      const headers = { 'X-Firm-Id': String(targetFirmId) };
      if (password) headers['X-Master-Password'] = password;
      if (API.token) headers['Authorization'] = 'Bearer ' + API.token;

      let url = `${API.BASE_URL}/api/backup/export?firmId=${encodeURIComponent(targetFirmId)}`;
      if (password) url += `&masterPassword=${encodeURIComponent(password)}`;
      if (API.token) url += `&token=${encodeURIComponent(API.token)}`;

      const res = await fetch(url, { headers });
      if (!res.ok) {
        let msg = `Export failed (HTTP ${res.status})`;
        try {
          const err = await res.json();
          if (err && err.error) msg = err.error;
          else if (err && err.message) msg = err.message;
        } catch (_) { }
        throw new Error(msg);
      }
      const blob = await res.blob();
      const disposition = res.headers.get('Content-Disposition') || '';
      let filename = `billsoft-backup-${BillsoftUtils.todayStr ? BillsoftUtils.todayStr() : new Date().toLocaleDateString('en-CA')}.json`;
      const match = disposition.match(/filename="?([^";]+)"?/);
      if (match && match[1]) filename = match[1].trim();

      if (window.rupeeDesktop && typeof window.rupeeDesktop.saveBackup === 'function') {
        const text = await blob.text();
        const saveRes = await window.rupeeDesktop.saveBackup({ data: text, defaultFilename: filename });
        if (saveRes && saveRes.canceled) {
          return { canceled: true };
        }
        if (!saveRes || !saveRes.success) {
          throw new Error((saveRes && saveRes.error) || 'Failed to save backup file to selected directory');
        }
        return { success: true, filePath: saveRes.filePath, filename: saveRes.filename || filename, size: saveRes.sizeBytes };
      }

      API._downloadBlob(blob, filename);
      return { success: true, filename };
    },
    exportAll: async (password) => {
      const headers = {};
      if (password) headers['X-Master-Password'] = password;
      if (API.token) headers['Authorization'] = 'Bearer ' + API.token;

      let url = `${API.BASE_URL}/api/backup/export/all`;
      const params = [];
      if (password) params.push(`masterPassword=${encodeURIComponent(password)}`);
      if (API.token) params.push(`token=${encodeURIComponent(API.token)}`);
      if (params.length > 0) url += `?${params.join('&')}`;

      const res = await fetch(url, { headers });
      if (!res.ok) {
        let msg = `Export failed (HTTP ${res.status})`;
        try {
          const err = await res.json();
          if (err && err.error) msg = err.error;
          else if (err && err.message) msg = err.message;
        } catch (_) { }
        throw new Error(msg);
      }
      const blob = await res.blob();
      const disposition = res.headers.get('Content-Disposition') || '';
      let filename = `billsoft-full-system-backup-${BillsoftUtils.todayStr ? BillsoftUtils.todayStr() : new Date().toLocaleDateString('en-CA')}.json`;
      const match = disposition.match(/filename="?([^";]+)"?/);
      if (match && match[1]) filename = match[1].trim();

      if (window.rupeeDesktop && typeof window.rupeeDesktop.saveBackup === 'function') {
        const text = await blob.text();
        const saveRes = await window.rupeeDesktop.saveBackup({ data: text, defaultFilename: filename });
        if (saveRes && saveRes.canceled) {
          return { canceled: true };
        }
        if (!saveRes || !saveRes.success) {
          throw new Error((saveRes && saveRes.error) || 'Failed to save full backup file to selected directory');
        }
        return { success: true, filePath: saveRes.filePath, filename: saveRes.filename || filename, size: saveRes.sizeBytes };
      }

      API._downloadBlob(blob, filename);
      return { success: true, filename };
    },
    inspect: async (file) => {
      const formData = new FormData();
      formData.append('file', file);
      return API._json('/api/backup/inspect', { method: 'POST', body: formData });
    },
    getImportProgress: () => API._json('/api/backup/import/progress'),
    importSelective: async (file, firmIds, mode, targetFirmId) => {
      const formData = new FormData();
      formData.append('file', file);
      if (firmIds && Array.isArray(firmIds)) {
        firmIds.forEach(id => formData.append('firmIds', id));
      }
      formData.append('mode', mode || 'clone');
      if (mode === 'merge' && targetFirmId) formData.append('targetFirmId', targetFirmId);
      return API._json('/api/backup/import/selective', { method: 'POST', body: formData });
    },
    import: async (file, mode) => {
      const formData = new FormData();
      formData.append('file', file);
      if (API.firmId) formData.append('firmId', API.firmId);
      formData.append('mode', mode || 'merge');
      return API._json('/api/backup/import', { method: 'POST', body: formData });
    },
    autoStatus: () => API._json('/api/backup/auto/status'),
    runAutoBackupNow: () => API._json('/api/backup/auto/run-now', { method: 'POST' }),
    downloadAutoBackupUrl: () => `${API.BASE_URL}/api/backup/auto/download`,
    inspectAuto: () => API._json('/api/backup/auto/inspect'),
    restoreAuto: async (firmIds, mode, targetFirmId) => {
      const formData = new FormData();
      if (firmIds && Array.isArray(firmIds)) {
        firmIds.forEach(id => formData.append('firmIds', id));
      }
      formData.append('mode', mode || 'clone');
      if (mode === 'merge' && targetFirmId) formData.append('targetFirmId', targetFirmId);
      return API._json('/api/backup/auto/restore', { method: 'POST', body: formData });
    },
    factoryReset: (password) => API._json('/api/backup/factory-reset', {
      method: 'POST',
      body: { confirm: 'RESET SOFTWARE', password: password || '', masterPassword: password || '' }
    })
  },

  // ─── Employees ───
  employees: {
    getAll: () => API._ensureFirmReady().then(() => API._json(API._qs('/api/employees'))),
    list: () => API._ensureFirmReady().then(() => API._json(API._qs('/api/employees'))),
    create: (data) => API._json('/api/employees', { method: 'POST', body: data }),
    update: (id, data) => API._json(`/api/employees/${id}`, { method: 'PUT', body: data }),
    delete: (id) => API._request(`/api/employees/${id}`, { method: 'DELETE' }),
    changeStatus: (id, isActive, reason) => API._json(`/api/employees/${id}/status`, { method: 'PUT', body: { isActive, reason } }),
    getAdvances: (id) => API._json(`/api/employees/${id}/advances`),
    addAdvance: (id, data) => API._json(`/api/employees/${id}/advances`, { method: 'POST', body: data }),
    getSalaries: (id) => API._json(`/api/employees/${id}/salaries`),
    processSalary: (id, data) => API._json(`/api/employees/${id}/salaries`, { method: 'POST', body: data }),
    getPromotions: (id) => API._json(`/api/employees/${id}/promotions`),
    addPromotion: (id, data) => API._json(`/api/employees/${id}/promotions`, { method: 'POST', body: data }),
    getYtd: (id) => API._json(`/api/employees/${id}/ytd`),
    applyPromotions: () => API._json(API._qs('/api/employees/apply-promotions'), { method: 'POST' }),
    // PDF downloads - returns blob
    payslipPdfUrl: (id, salaryId, options = {}) => API._qs(`/api/employees/${id}/salaries/${salaryId}/payslip`, options),
    downloadPayslipPdf: async (id, salaryId, options = {}) => {
      const res = await API._request(API._qs(`/api/employees/${id}/salaries/${salaryId}/payslip`, options));
      const blob = await res.blob();
      return new Blob([blob], { type: 'application/pdf' });
    },
    statementPdfUrl: (id, from, to, options = {}) => {
      const params = { ...options };
      if (from) params.from = from;
      if (to) params.to = to;
      return API._qs(`/api/employees/${id}/statement`, params);
    },
    downloadStatementPdf: async (id, from, to, options = {}) => {
      const params = { ...options };
      if (from) params.from = from;
      if (to) params.to = to;
      const res = await API._request(API._qs(`/api/employees/${id}/statement`, params));
      const blob = await res.blob();
      return new Blob([blob], { type: 'application/pdf' });
    },
    exportEmployeesCsv: async () => {
      const res = await API._request(API._qs('/api/employees/export/csv'));
      const blob = await res.blob();
      return new Blob([blob], { type: 'text/csv' });
    },
    exportSalariesCsv: async (id) => {
      const res = await API._request(`/api/employees/${id}/salaries/export/csv`);
      const blob = await res.blob();
      return new Blob([blob], { type: 'text/csv' });
    },
    exportAdvancesCsv: async (id) => {
      const res = await API._request(`/api/employees/${id}/advances/export/csv`);
      const blob = await res.blob();
      return new Blob([blob], { type: 'text/csv' });
    },
    // F10: Employee Analytics
    analytics: () => {
      return API._ensureFirmReady().then(() => API._json(API._qs('/api/employees/analytics')));
    },
    // F2: Bulk Salary Processing
    bulkSalary: (data) => API._ensureFirmReady().then(() => API._json('/api/employees/bulk-salary', { method: 'POST', body: data })),
    // F1: Attendance
    attendance: {
      get: (id) => API._json(`/api/employees/${id}/attendance`),
      set: (id, date, status, remarks) => API._json(`/api/employees/${id}/attendance`, {
        method: 'POST',
        body: { date, status, remarks }
      }),
      getRange: (id, from, to) => API._json(`/api/employees/${id}/attendance/range?from=${from}&to=${to}`),
      getMonth: (id, year, month) => API._json(`/api/employees/${id}/attendance/month/${year}/${month}`)
    },
    // F3: Documents
    documents: {
      list: (id) => API._json(`/api/employees/${id}/documents`),
      upload: async (id, typeOrData, file, customName) => {
        if (typeof typeOrData === 'object' && typeOrData.dataBase64) {
          return API._json(`/api/employees/${id}/documents`, {
            method: 'POST',
            body: typeOrData
          });
        }
        return new Promise((resolve, reject) => {
          const reader = new FileReader();
          reader.onload = () => {
            const base64 = reader.result;
            const finalName = customName || (file && file.name) || 'document';
            API._json(`/api/employees/${id}/documents`, {
              method: 'POST',
              body: { type: typeOrData || 'Other Document', fileName: finalName, dataBase64: base64 }
            }).then(resolve).catch(reject);
          };
          reader.onerror = () => reject(new Error('Failed to read file'));
          reader.readAsDataURL(file);
        });
      },
      delete: (docId) => API._request(`/api/employees/documents/${docId}`, { method: 'DELETE' }),
      viewUrl: (docId) => `${API.BASE_URL}/api/employees/documents/${docId}/view`,
      downloadUrl: (docId) => `${API.BASE_URL}/api/employees/documents/${docId}/download`
    },
    // F4: Leave Management
    leaves: {
      list: (id) => API._json(`/api/employees/${id}/leaves`),
      request: (id, data) => API._json(`/api/employees/${id}/leaves`, { method: 'POST', body: data }),
      approve: (leaveId) => API._json(`/api/employees/leaves/${leaveId}/approve`, { method: 'PUT' }),
      reject: (leaveId, reason) => API._json(`/api/employees/leaves/${leaveId}/reject`, { method: 'PUT', body: { reason } })
    },
    // F5: CSV Export
    exportCsv: () => API._request(API._qs('/api/employees/export/csv')).then(r => r.blob()),
    exportSalariesCsv: (id) => API._request(`/api/employees/${id}/salaries/export/csv`).then(r => r.blob()),
    exportAdvancesCsv: (id) => API._request(`/api/employees/${id}/advances/export/csv`).then(r => r.blob())
  },

  // ─── Quotations / Estimates Helper ───
  estimates: {
    list: (page = 0, size = 50) => API.invoices.listEstimates(page, size),
    create: (data, firmIdOverride) => API.invoices.createEstimate(data, firmIdOverride),
    convert: (id, data, firmIdOverride) => API.invoices.convertEstimate(id, data, firmIdOverride),
    downloadPdf: (id, optionsOrSize = 'A4') => API.invoices.downloadPdf(id, optionsOrSize),
    pdfUrl: (id, optionsOrSize = 'A4') => API.invoices.pdfUrl(id, optionsOrSize)
  },
  quotations: {
    list: (page = 0, size = 50) => API.invoices.listEstimates(page, size),
    create: (data, firmIdOverride) => API.invoices.createEstimate(data, firmIdOverride),
    convert: (id, data, firmIdOverride) => API.invoices.convertEstimate(id, data, firmIdOverride),
    downloadPdf: (id, optionsOrSize = 'A4') => API.invoices.downloadPdf(id, optionsOrSize),
    pdfUrl: (id, optionsOrSize = 'A4') => API.invoices.pdfUrl(id, optionsOrSize)
  },

  // ─── System & Updates ───
  system: {
    updateStatus: (forceRefresh = false) => API._json(forceRefresh ? '/api/system/update-status?force=true' : '/api/system/update-status'),
    getReleaseNotes: (version, refresh = false) => API._json('/api/system/release-notes' + (version ? '?version=' + encodeURIComponent(version) + (refresh ? '&refresh=true' : '') : (refresh ? '?refresh=true' : ''))),
    applyUpdate: (targetVersion) => API._json('/api/system/apply-update' + (targetVersion ? '?targetVersion=' + encodeURIComponent(targetVersion) : ''), {
      method: 'POST'
    }),
    remindLater: () => API._json('/api/system/remind-later', {
      method: 'POST'
    }),
    pauseUpdate: () => API._json('/api/system/pause-update', {
      method: 'POST'
    }),
    resumeUpdate: () => API._json('/api/system/resume-update', {
      method: 'POST'
    }),
    retryUpdate: () => API._json('/api/system/retry-update', {
      method: 'POST'
    }),
    installUpdate: () => API._json('/api/system/install-update', {
      method: 'POST'
    }),
    uploadManualUpdate: (file, confirmReplace = false) => {
      const formData = new FormData();
      formData.append('file', file);
      return API._json(`/api/system/manual-update/upload${confirmReplace ? '?confirmReplace=true' : ''}`, {
        method: 'POST',
        body: formData
      });
    },
    stageLocalManualUpdate: (packagePath, confirmReplace = false) => API._json(
      `/api/system/manual-update/stage-local?packagePath=${encodeURIComponent(packagePath)}${confirmReplace ? '&confirmReplace=true' : ''}`,
      { method: 'POST' }
    ),
    cancelUpdate: () => API._json('/api/system/cancel-update', {
      method: 'POST'
    }),
    resetUpdateState: () => API._json('/api/system/reset-update-state', {
      method: 'POST'
    }),
    checkUpdateComplete: () => API._json('/api/system/check-update-complete'),
    updateDiagnostics: () => API._json('/api/system/update-diagnostics'),
    getDevLogs: () => API._json('/api/system/dev-logs'),
    setDevLogs: (enabled) => API._json('/api/system/dev-logs', {
      method: 'POST',
      body: { enabled }
    }),
    exportDevLogsUrl: () => `${API.BASE_URL}/api/system/dev-logs/export`,
    getDeveloperAccessStatus: () => API._json('/api/system/developer-access/status'),
    verifyDeveloperPin: (pin) => API._json('/api/system/developer-access/verify', {
      method: 'POST',
      body: { pin }
    }),
    lockDeveloperAccess: () => API._json('/api/system/developer-access/lock', {
      method: 'POST'
    }),
    metrics: () => API._json('/api/health/metrics'),
    health: () => API._json('/api/health'),
    diagnostics: () => API._json('/api/health/diagnostics'),
    heartbeat: (firmId) => API._json(API._qs('/api/system/heartbeat', { firmId })),
    getNetworkStatus: (forceRefresh) => API._json(API._qs('/api/system/network-status', { forceRefresh }))
  },

  // ─── OmniSearch Read-Model Service (Authoritative Business Query Layer) ───
  omnisearch: {
    customer: (query, customerId) => API._json(API._qs('/api/omnisearch/customer', { query, customerId })),
    vendor: (query, vendorId) => API._json(API._qs('/api/omnisearch/vendor', { query, vendorId })),
    invoice: (query, invoiceId, estimateNumber) => API._json(API._qs('/api/omnisearch/invoice', { query, invoiceId, estimateNumber })),
    sales: (period, startDate, endDate, groupBy) => API._json(API._qs('/api/omnisearch/sales', { period, range: period, from: startDate, to: endDate, startDate, endDate, groupBy })),
    expenses: (period, startDate, endDate, category) => API._json(API._qs('/api/omnisearch/expenses', { period, range: period, from: startDate, to: endDate, startDate, endDate, category })),
    inventory: (query, filter) => API._json(API._qs('/api/omnisearch/inventory', { query, filter })),
    hr: (query, employeeId, date) => API._json(API._qs('/api/omnisearch/hr', { query, employeeId, date })),
    salaries: (employeeName, period) => API._json(API._qs('/api/omnisearch/salaries', { employeeName, period, range: period })),
    advances: (employeeName) => API._json(API._qs('/api/omnisearch/advances', { employeeName })),
    returns: (query, period) => API._json(API._qs('/api/omnisearch/returns', { query, period, range: period })),
    collections: (query, period, mode) => API._json(API._qs('/api/omnisearch/collections', { query, period, range: period, mode })),
    vendorPayouts: (vendorName, period) => API._json(API._qs('/api/omnisearch/vendor-payouts', { vendorName, period, range: period })),
    purchaseOrders: (query, status) => API._json(API._qs('/api/omnisearch/purchase-orders', { query, status })),
    stockMovements: (query, period) => API._json(API._qs('/api/omnisearch/stock-movements', { query, period })),
    ledger: (entityType, name, id) => API._json(API._qs('/api/omnisearch/ledger', { entityType, name, id })),
    aggregate: () => API._json(API._qs('/api/omnisearch/aggregate')),
    search: (query) => API._json(API._qs('/api/omnisearch/search', { query })),
    aging: () => API._json(API._qs('/api/omnisearch/aging'))
  },

  // ─── Licensing & Expiry Snooze ───
  licensing: {
    status: () => API._json('/api/licensing/status'),
    checkOnline: () => API._json('/api/licensing/check-online', { method: 'POST' }),
    activate: (payload) => API._json('/api/licensing/activate', { method: 'POST', body: payload }),
    initTrial: () => API._json('/api/licensing/init-trial', { method: 'POST' }),
    qr: () => API._json('/api/licensing/qr'),
    messages: () => API._json('/api/licensing/messages'),
    markMessageRead: (id) => API._json(`/api/licensing/messages/${id}/read`, { method: 'POST' }),
    snoozeLicense: (duration) => API._json('/api/licensing/snooze/license', { method: 'POST', body: { duration } })
  },

  // ─── Canonical Notifications (Bell + Inbox + Preferences) ───
  notifications: {
    createOrUpdate: (request) => API._json('/api/notifications', { method: 'POST', body: request }),
    create: (request) => API._json('/api/notifications', { method: 'POST', body: request }),
    summary: (firmId) => API._json(API._qs('/api/notifications/summary', { firmId })),
    list: (params = {}) => API._json(API._qs('/api/notifications', params)),
    get: (id) => API._json(`/api/notifications/${id}`),
    markRead: (id) => API._json(`/api/notifications/${id}/read`, { method: 'POST' }),
    markAllRead: (firmId) => API._json(API._qs('/api/notifications/read-all', { firmId }), { method: 'POST' }),
    snooze: (id, duration = '1d') => API._json(`/api/notifications/${id}/snooze`, { method: 'POST', body: { duration } }),
    dismiss: (id) => API._json(`/api/notifications/${id}/dismiss`, { method: 'POST' }),
    executeAction: (id, actionChoice = 'PRIMARY', payload = null) => API._json(`/api/notifications/${id}/action`, { method: 'POST', body: { actionChoice, payload } }),
    action: (id, actionChoice = 'PRIMARY', payload = null) => API._json(`/api/notifications/${id}/action`, { method: 'POST', body: { actionChoice, payload } }),
    getPreferences: (firmId) => API._json(API._qs('/api/notifications/preferences', { firmId })),
    savePreferences: (prefs, firmId) => API._json(API._qs('/api/notifications/preferences', { firmId }), { method: 'PUT', body: prefs })
  },

  // ─── Global Announcements ───
  announcements: {
    get: (force = false) => API._json(force ? '/api/announcements?force=true' : '/api/announcements'),
    refresh: () => API._json('/api/announcements/refresh', { method: 'POST' }),
    acknowledge: (key) => API._json('/api/announcements/acknowledge', { method: 'POST', body: { key } }),
    getAcknowledged: () => API._json('/api/announcements/acknowledged')
  },

  // ─── Saved / Uncatalogued Items & Deduplication ───
  savedItems: {
    getUnifiedAutocomplete: (q, firmIdOverride) => {
      return API._ensureFirmReady().then(() => {
        const fid = firmIdOverride || API.firmId;
        const headers = fid ? { 'X-Firm-Id': String(fid) } : {};
        return API._json(API._qs('/api/items/autocomplete', { q, ...(fid ? { firmId: fid } : {}) }), { headers });
      });
    },
    list: () => API._json(API._qs('/api/saved-items')),
    promote: (id, payload) => API._json(API._qs(`/api/saved-items/${id}/promote`), { method: 'POST', body: payload }),
    delete: (id) => API._json(API._qs(`/api/saved-items/${id}`), { method: 'DELETE' })
  },
  deduplication: {
    getCandidates: () => API._json(API._qs('/api/items/duplicates')),
    dismiss: (payload) => API._json(API._qs('/api/items/duplicates/dismiss'), { method: 'POST', body: payload }),
    merge: (payload) => API._json(API._qs('/api/items/merge'), { method: 'POST', body: payload }),
    batchMerge: (payload) => API._json(API._qs('/api/items/merge/batch'), { method: 'POST', body: payload })
  },

  // ─── Product Insights, Demand Forecasting & Smart Restocking ───
  forecast: {
    getInsights: (productId) => API._json(API._qs(`/api/forecast/products/${productId}/insights`)),
    getTrends: (productId, range = '90d') => API._json(API._qs(`/api/forecast/products/${productId}/trends`, { range })),
    getTrajectory: (productId) => API._json(API._qs(`/api/forecast/products/${productId}/trajectory`)),
    getRestock: (productId) => API._json(API._qs(`/api/forecast/products/${productId}/restock`)),
    getRestockExplanation: (productId) => API._json(API._qs(`/api/forecast/products/${productId}/restock/explanation`)),
    getConfig: (productId) => API._json(API._qs(`/api/forecast/products/${productId}/config`)),
    updateConfig: (productId, payload) => API._json(API._qs(`/api/forecast/products/${productId}/config`), { method: 'PUT', body: payload }),
    getRecommendations: (params = {}) => API._json(API._qs('/api/forecast/restock/recommendations', params)),
    getInventorySummary: () => API._json(API._qs('/api/forecast/inventory-summary')),
    getSyncStatus: (targetFirmId) => {
      const fid = targetFirmId || API.firmId;
      return API._json(API._qs('/api/forecast/sync/status', fid ? { firmId: fid } : {}));
    },
    // adminSync: (targetFirmId) => supports targetFirmId and optional options { force, async }
    adminSync: (targetFirmId, opts = {}) => {
      const fid = targetFirmId || API.firmId;
      const q = { firmId: fid };
      if (opts && opts.force) q.force = true;
      if (opts && opts.async) q.async = true;
      return API._json(API._qs('/api/forecast/admin/sync', q), {
        method: 'POST',
        headers: fid ? { 'X-Firm-Id': String(fid) } : {}
      });
    },
    syncService: typeof window !== 'undefined' ? window.ForecastSyncService : null
  },

  // ── Debtors & Collections Management ──
  debtors: {
    overview: () => API._ensureFirmReady().then(() => API._json(API._qs('/api/debtors/overview'))),
    list: (params = {}) => API._ensureFirmReady().then(() => API._json(API._qs('/api/debtors', params))),
    detail: (customerId) => API._ensureFirmReady().then(() => API._json(API._qs(`/api/debtors/${customerId}`))),
    overdueInvoices: (customerId) => API._ensureFirmReady().then(() => API._json(API._qs(`/api/debtors/${customerId}/overdue-invoices`))),
    firmOverdueInvoices: () => API._ensureFirmReady().then(() => API._json(API._qs('/api/debtors/overdue-invoices'))),
    timeline: (customerId) => API._ensureFirmReady().then(() => API._json(API._qs(`/api/debtors/${customerId}/timeline`))),
    paymentHistory: (customerId) => API._ensureFirmReady().then(() => API._json(API._qs(`/api/debtors/${customerId}/payment-history`))),
    followUps: (status = 'ALL') => API._ensureFirmReady().then(() => API._json(API._qs('/api/debtors/follow-ups', { status }))),
    promises: (params = {}) => API._ensureFirmReady().then(() => API._json(API._qs('/api/debtors/promises', params))),
    invoicePromises: (invoiceId) => API._ensureFirmReady().then(() => API._json(API._qs(`/api/debtors/promises/invoice/${invoiceId}`))),
    createPromise: (data) => API._ensureFirmReady().then(() => API._json(API._qs('/api/debtors/promises'), { method: 'POST', body: data })),
    editPromise: (promiseId, data) => API._ensureFirmReady().then(() => API._json(API._qs(`/api/debtors/promises/${promiseId}`), { method: 'PUT', body: data })),
    cancelPromise: (promiseId, reason) => API._ensureFirmReady().then(() => API._json(API._qs(`/api/debtors/promises/${promiseId}`, { reason }), { method: 'DELETE' })),
    promiseHistory: (promiseId) => API._ensureFirmReady().then(() => API._json(API._qs(`/api/debtors/promises/${promiseId}/history`))),
    updatePromiseStatus: (promiseId, data) => API._ensureFirmReady().then(() => API._json(API._qs(`/api/debtors/promises/${promiseId}/status`), { method: 'PUT', body: data })),
    logActivity: (data) => API._ensureFirmReady().then(() => API._json(API._qs('/api/debtors/activity'), { method: 'POST', body: data })),
    exportCsvUrl: () => API._qs('/api/debtors/export/csv'),
    exportExcelUrl: () => API._qs('/api/debtors/export/excel'),
    exportPdfUrl: () => API._qs('/api/debtors/export/pdf')
  },

  // ─── Demo Mode ───
  demo: {
    getStatus: () => API._json(API._qs('/api/demo/status')),
    enter: (pin = '0000') => API._json(API._qs('/api/demo/enter'), { method: 'POST', body: { pin } }),
    exit: () => API._json(API._qs('/api/demo/exit'), { method: 'POST' }),
    reset: () => API._json(API._qs('/api/demo/reset'), { method: 'POST' })
  },

  // ─── Business Statistics, UoW Run Rate & Storage Diagnostics ───
  statistics: {
    uowRunRate: (firmId, allFirms = false) => API._ensureFirmReady().then(() =>
      API._json(API._qs('/api/statistics/uow-run-rate', allFirms ? { allFirms: true } : { firmId }))
    ),
    business: (params = {}) => API._ensureFirmReady().then(() =>
      API._json(API._qs('/api/statistics/business', params))
    ),
    storage: () => API._json('/api/statistics/storage')
  }
};

if (typeof window !== 'undefined') {
  window.API = API;
}
