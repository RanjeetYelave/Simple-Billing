/**
 * ProductIntelligence.js
 * Comprehensive Product Insights, Demand Forecasting & Smart Restocking UI components.
 * Native SVG Visualization, Explainable Replenishment Advisory, and Cross-Navigation.
 */

(function (root, factory) {
  if (typeof define === 'function' && define.amd) {
    define(['react'], factory);
  } else if (typeof module === 'object' && module.exports) {
    module.exports = factory(require('react'));
  } else {
    const exports = factory(root.React);
    root.DemandForecastChart = exports.DemandForecastChart;
    root.ProductDetailDrawer = exports.ProductDetailDrawer;
    root.ProductIntelligenceHub = exports.ProductIntelligenceHub;
    root.SmartReorderView = exports.SmartReorderView;
    root.BulkProductAddModal = exports.BulkProductAddModal;
    root.InventoryBulkEditModal = exports.InventoryBulkEditModal;
    root.ProductMasterBulkEditModal = exports.ProductMasterBulkEditModal;
    root.PricingProfileManager = exports.PricingProfileManager;
  }
}(typeof self !== 'undefined' ? self : this, function (React) {
  const { useState, useEffect, useMemo, useCallback } = React;
  const Grid = typeof CompactEditableGrid !== 'undefined'
    ? CompactEditableGrid
    : (typeof window !== 'undefined' && window.CompactEditableGrid
      ? window.CompactEditableGrid
      : (typeof require === 'function' ? (() => { try { return require('./CompactEditableGrid').CompactEditableGrid; } catch (e) { return null; } })() : null));

  // Helper formatting
  const fmtNum = (val, dec = 2) => {
    if (val === null || val === undefined || isNaN(Number(val))) return '0';
    return Number(val).toLocaleString(undefined, { minimumFractionDigits: 0, maximumFractionDigits: dec });
  };

  const fmtCurrency = (val) => {
    if (typeof BillsoftUtils !== 'undefined' && BillsoftUtils.formatCurrency) {
      return BillsoftUtils.formatCurrency(val || 0);
    }
    return '₹' + fmtNum(val, 2);
  };

  // ═══════════════════════════════════════════════════════════════════
  // 1. DEMAND FORECAST CHART (Native SVG)
  // ═══════════════════════════════════════════════════════════════════
  function DemandForecastChart({
    historicalPoints = [],
    trajectoryPoints = [],
    selectedHorizon = 30,
    confidenceLevel = 'MEDIUM',
    confidenceScore = 80
  }) {
    const [hoveredPoint, setHoveredPoint] = useState(null);

    // Limit trajectory by selected horizon
    const activeTrajectory = useMemo(() => {
      if (!trajectoryPoints || trajectoryPoints.length === 0) return [];
      return trajectoryPoints.slice(0, selectedHorizon);
    }, [trajectoryPoints, selectedHorizon]);

    const activeHistorical = useMemo(() => {
      if (!historicalPoints || historicalPoints.length === 0) return [];
      // Show up to last 90 days of history on chart
      return historicalPoints.slice(-90);
    }, [historicalPoints]);

    const svgWidth = 760;
    const svgHeight = 240;
    const padLeft = 55;
    const padRight = 30;
    const padTop = 30;
    const padBottom = 35;

    const chartW = svgWidth - padLeft - padRight;
    const chartH = svgHeight - padTop - padBottom;

    // Combine data points
    const combinedData = useMemo(() => {
      const items = [];
      activeHistorical.forEach(h => {
        items.push({
          date: h.date,
          value: Number(h.netDemand != null ? h.netDemand : (h.grossDemand || 0)),
          isForecast: false,
          raw: h
        });
      });
      activeTrajectory.forEach(t => {
        items.push({
          date: t.date,
          value: Number(t.predictedDemand || 0),
          isForecast: true,
          raw: t
        });
      });
      return items;
    }, [activeHistorical, activeTrajectory]);

    const maxValue = useMemo(() => {
      let max = 5;
      combinedData.forEach(d => {
        if (d.value > max) max = d.value;
      });
      return max * 1.15;
    }, [combinedData]);

    const histCount = activeHistorical.length;
    const totalCount = combinedData.length;

    const points = useMemo(() => {
      if (totalCount === 0) return [];
      const timestamps = combinedData.map(d => {
        if (!d.date) return 0;
        const ts = new Date(d.date).getTime();
        return isNaN(ts) ? 0 : ts;
      });
      const validTs = timestamps.filter(t => t > 0);
      const minTs = validTs.length > 0 ? Math.min(...validTs) : 0;
      const maxTs = validTs.length > 0 ? Math.max(...validTs) : 0;
      const tsSpan = maxTs - minTs;

      return combinedData.map((d, i) => {
        let x;
        if (tsSpan > 0 && timestamps[i] >= minTs) {
          x = padLeft + ((timestamps[i] - minTs) / tsSpan) * chartW;
        } else {
          x = padLeft + (totalCount > 1 ? (i / (totalCount - 1)) * chartW : chartW / 2);
        }
        const y = padTop + chartH - (maxValue > 0 ? (d.value / maxValue) * chartH : 0);
        return { ...d, x, y, index: i, timestamp: timestamps[i] };
      });
    }, [combinedData, totalCount, chartW, chartH, maxValue]);

    // Split paths for historical and forecast
    const histPoints = points.filter(p => !p.isForecast);
    const forecastPoints = points.filter(p => p.isForecast);

    // Build historical line & area path
    let histLinePath = '';
    let histAreaPath = '';
    if (histPoints.length > 0) {
      histLinePath = `M ${histPoints[0].x} ${histPoints[0].y}`;
      for (let i = 1; i < histPoints.length; i++) {
        histLinePath += ` L ${histPoints[i].x} ${histPoints[i].y}`;
      }
      histAreaPath = `${histLinePath} L ${histPoints[histPoints.length - 1].x} ${padTop + chartH} L ${histPoints[0].x} ${padTop + chartH} Z`;
    }

    // Build forecast line path connecting from last historical point
    let forecastLinePath = '';
    let forecastAreaPath = '';
    if (forecastPoints.length > 0) {
      const startPt = histPoints.length > 0 ? histPoints[histPoints.length - 1] : forecastPoints[0];
      forecastLinePath = `M ${startPt.x} ${startPt.y}`;
      for (let i = 0; i < forecastPoints.length; i++) {
        forecastLinePath += ` L ${forecastPoints[i].x} ${forecastPoints[i].y}`;
      }
      forecastAreaPath = `${forecastLinePath} L ${forecastPoints[forecastPoints.length - 1].x} ${padTop + chartH} L ${startPt.x} ${padTop + chartH} Z`;
    }

    const todayX = histPoints.length > 0 ? histPoints[histPoints.length - 1].x : padLeft;

    if (combinedData.length === 0) {
      return React.createElement('div', {
        style: {
          height: 200,
          display: 'flex',
          flexDirection: 'column',
          alignItems: 'center',
          justifyContent: 'center',
          color: 'var(--text-secondary)'
        }
      },
        React.createElement('div', { style: { fontSize: '1.75rem', marginBottom: 8 } }, '📈'),
        React.createElement('div', { style: { fontWeight: 600 } }, 'No forecast trajectory available yet.'),
        React.createElement('div', { style: { fontSize: '0.8rem', marginTop: 4 } }, 'Run incremental or nightly sync to generate demand trajectory.')
      );
    }

    return React.createElement('div', { style: { width: '100%', position: 'relative' } },
      React.createElement('svg', {
        viewBox: `0 0 ${svgWidth} ${svgHeight}`,
        style: { width: '100%', height: 'auto', overflow: 'visible' },
        onMouseLeave: () => setHoveredPoint(null)
      },
        // Gradients & Defs
        React.createElement('defs', null,
          React.createElement('linearGradient', { id: 'histAreaGrad', x1: '0', y1: '0', x2: '0', y2: '1' },
            React.createElement('stop', { offset: '0%', stopColor: '#3b82f6', stopOpacity: '0.28' }),
            React.createElement('stop', { offset: '100%', stopColor: '#3b82f6', stopOpacity: '0.02' })
          ),
          React.createElement('linearGradient', { id: 'forecastAreaGrad', x1: '0', y1: '0', x2: '0', y2: '1' },
            React.createElement('stop', { offset: '0%', stopColor: '#8b5cf6', stopOpacity: '0.22' }),
            React.createElement('stop', { offset: '100%', stopColor: '#8b5cf6', stopOpacity: '0.01' })
          )
        ),

        // Gridlines
        [0, 0.25, 0.5, 0.75, 1.0].map((frac, idx) => {
          const y = padTop + chartH - frac * chartH;
          const val = maxValue * frac;
          return React.createElement('g', { key: idx },
            React.createElement('line', {
              x1: padLeft,
              y1: y,
              x2: svgWidth - padRight,
              y2: y,
              stroke: 'var(--border, #e2e8f0)',
              strokeDasharray: frac === 0 ? 'none' : '3,3',
              strokeWidth: 1
            }),
            React.createElement('text', {
              x: padLeft - 8,
              y: y + 4,
              textAnchor: 'end',
              fontSize: 10,
              fill: 'var(--text-secondary, #64748b)'
            }, fmtNum(val, 1))
          );
        }),

        // Today Divider Marker
        histPoints.length > 0 && React.createElement('g', null,
          React.createElement('line', {
            x1: todayX,
            y1: padTop,
            x2: todayX,
            y2: padTop + chartH,
            stroke: '#6366f1',
            strokeWidth: 1.5,
            strokeDasharray: '4,4'
          }),
          React.createElement('text', {
            x: todayX,
            y: padTop - 10,
            textAnchor: 'middle',
            fontSize: 10,
            fontWeight: 700,
            fill: '#6366f1'
          }, 'TODAY (Horizon Start)')
        ),

        // Historical Area & Line
        histAreaPath && React.createElement('path', { d: histAreaPath, fill: 'url(#histAreaGrad)' }),
        histLinePath && React.createElement('path', {
          d: histLinePath,
          fill: 'none',
          stroke: '#3b82f6',
          strokeWidth: 2.2,
          strokeLinecap: 'round'
        }),

        // Forecast Area & Line
        forecastAreaPath && React.createElement('path', { d: forecastAreaPath, fill: 'url(#forecastAreaGrad)' }),
        forecastLinePath && React.createElement('path', {
          d: forecastLinePath,
          fill: 'none',
          stroke: '#8b5cf6',
          strokeWidth: 2.2,
          strokeDasharray: '5,3',
          strokeLinecap: 'round'
        }),

        // Interactive Points / Hover Targets
        points.map((p, i) => {
          const isSelected = hoveredPoint && hoveredPoint.index === p.index;
          return React.createElement('g', {
            key: i,
            onMouseEnter: () => setHoveredPoint(p),
            style: { cursor: 'pointer' }
          },
            // Invisible wider touch hit target
            React.createElement('circle', { cx: p.x, cy: p.y, r: 8, fill: 'transparent' }),
            (isSelected || i === 0 || i === points.length - 1 || (!p.isForecast && i === histPoints.length - 1)) &&
            React.createElement('circle', {
              cx: p.x,
              cy: p.y,
              r: isSelected ? 5.5 : 3.5,
              fill: p.isForecast ? '#8b5cf6' : '#3b82f6',
              stroke: '#ffffff',
              strokeWidth: 2
            })
          );
        })
      ),

      // Tooltip Card
      hoveredPoint && React.createElement('div', {
        style: {
          position: 'absolute',
          left: Math.min(Math.max(hoveredPoint.x - 70, 10), svgWidth - 160),
          top: Math.max(hoveredPoint.y - 65, 0),
          background: 'rgba(15, 23, 42, 0.92)',
          color: '#ffffff',
          padding: '6px 12px',
          borderRadius: 8,
          fontSize: '0.75rem',
          pointerEvents: 'none',
          boxShadow: '0 4px 12px rgba(0,0,0,0.25)',
          zIndex: 10,
          whiteSpace: 'nowrap'
        }
      },
        React.createElement('div', { style: { fontWeight: 700, fontSize: '0.8rem', display: 'flex', alignItems: 'center', gap: 6 } },
          hoveredPoint.isForecast ? '🔮 Forecast' : '📊 Actual Sales',
          React.createElement('span', { style: { opacity: 0.75, fontWeight: 400 } }, hoveredPoint.date)
        ),
        React.createElement('div', { style: { marginTop: 3, display: 'flex', gap: 10 } },
          React.createElement('span', null, 'Demand: ', React.createElement('b', null, fmtNum(hoveredPoint.value, 2), ' units')),
          hoveredPoint.isForecast && confidenceLevel && React.createElement('span', { style: { color: '#a78bfa' } }, `(${confidenceLevel} Conf)`)
        )
      ),

      // Legend
      React.createElement('div', {
        style: {
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          marginTop: 10,
          padding: '0 8px',
          fontSize: '0.78rem',
          color: 'var(--text-secondary)'
        }
      },
        React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 16 } },
          React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 6 } },
            React.createElement('span', { style: { width: 12, height: 3, background: '#3b82f6', borderRadius: 2, display: 'inline-block' } }),
            'Historical Demand'
          ),
          React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 6 } },
            React.createElement('span', { style: { width: 12, height: 3, background: '#8b5cf6', borderTop: '2px dashed #8b5cf6', borderRadius: 2, display: 'inline-block' } }),
            `Forecast Trajectory (${selectedHorizon}D)`
          )
        ),
        React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 8 } },
          React.createElement('span', { className: `badge-conf-${(confidenceLevel || 'LOW').toLowerCase()}` },
            `Confidence: ${confidenceLevel} (${fmtNum(confidenceScore, 0)}%)`
          )
        )
      )
    );
  }

  // ═══════════════════════════════════════════════════════════════════
  // 2. PRODUCT DETAIL DRAWER
  // ═══════════════════════════════════════════════════════════════════
  function ProductDetailDrawer({ productId, onClose, onUseRecommendation, onViewSmartReorder }) {
    const [loading, setLoading] = useState(true);
    const [insights, setInsights] = useState(null);
    const [trends, setTrends] = useState(null);
    const [trajectory, setTrajectory] = useState(null);
    const [explanation, setExplanation] = useState(null);
    const [config, setConfig] = useState(null);
    const [selectedHorizon, setSelectedHorizon] = useState(30);
    const [showConfigModal, setShowConfigModal] = useState(false);
    const [configForm, setConfigForm] = useState({
      leadTimeDays: 7,
      reviewPeriodDays: 14,
      minimumOrderQty: 1,
      packSize: 1,
      safetyStockOverride: ''
    });

    const loadData = useCallback(() => {
      if (!productId) return;
      setLoading(true);
      Promise.all([
        API.forecast.getInsights(productId),
        API.forecast.getTrends(productId, '90d').catch(() => null),
        API.forecast.getTrajectory(productId).catch(() => null),
        API.forecast.getRestockExplanation(productId).catch(() => null),
        API.forecast.getConfig(productId).catch(() => null)
      ]).then(([ins, tr, traj, expl, cfg]) => {
        setInsights(ins);
        setTrends(tr);
        setTrajectory(traj);
        setExplanation(expl);
        setConfig(cfg);
        if (cfg) {
          setConfigForm({
            leadTimeDays: cfg.leadTimeDays || 7,
            reviewPeriodDays: cfg.reviewPeriodDays || 14,
            minimumOrderQty: cfg.minimumOrderQty || 1,
            packSize: cfg.packSize || 1,
            safetyStockOverride: cfg.safetyStockOverride != null ? String(cfg.safetyStockOverride) : ''
          });
        }
        setLoading(false);
      }).catch(err => {
        console.error('Failed to load product intelligence details:', err);
        setLoading(false);
      });
    }, [productId]);

    useEffect(() => {
      loadData();
    }, [loadData]);

    const handleSaveConfig = async () => {
      try {
        await API.forecast.updateConfig(productId, {
          leadTimeDays: parseInt(configForm.leadTimeDays, 10) || 7,
          reviewPeriodDays: parseInt(configForm.reviewPeriodDays, 10) || 14,
          minimumOrderQty: parseFloat(configForm.minimumOrderQty) || 1,
          packSize: parseFloat(configForm.packSize) || 1,
          safetyStockOverride: configForm.safetyStockOverride ? parseFloat(configForm.safetyStockOverride) : null
        });
        if (typeof showToast === 'function') showToast('Product replenishment parameters updated', 'success');
        setShowConfigModal(false);
        loadData();
      } catch (err) {
        console.error(err);
        if (typeof showToast === 'function') showToast('Failed to update config', 'error');
      }
    };

    if (!productId) return null;

    return React.createElement('div', {
      className: 'forecast-drawer-backdrop',
      onClick: (e) => { if (e.target === e.currentTarget) onClose(); }
    },
      React.createElement('div', { className: 'forecast-drawer-panel' },
        // Header
        React.createElement('div', { className: 'forecast-drawer-header' },
          React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 12 } },
            React.createElement('div', {
              style: {
                width: 42,
                height: 42,
                borderRadius: 10,
                background: 'rgba(99, 102, 241, 0.1)',
                color: '#6366f1',
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'center',
                fontSize: '1.3rem'
              }
            }, '📊'),
            React.createElement('div', null,
              React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 8 } },
                React.createElement('h3', { style: { margin: 0, fontSize: '1.2rem', fontWeight: 700 } },
                  insights ? insights.productName : 'Product Intelligence'
                ),
                insights && React.createElement('span', {
                  className: 'badge',
                  style: { fontSize: '0.7rem', textTransform: 'uppercase' }
                }, insights.itemType || 'GOODS')
              ),
              React.createElement('div', { style: { fontSize: '0.78rem', color: 'var(--text-secondary)', marginTop: 2 } },
                `${insights && insights.hsnCode ? `HSN: ${insights.hsnCode} • ` : (insights && insights.sku ? `SKU: ${insights.sku} • ` : '')}Category: ${insights && insights.category ? insights.category : 'General'}`
              )
            )
          ),
          React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 8 } },
            React.createElement('button', {
              className: 'btn btn-outline btn-sm',
              onClick: () => setShowConfigModal(!showConfigModal),
              title: 'Edit Lead Time, MOQ, Pack Size & Safety Stock'
            }, '⚙️ Params'),
            React.createElement('button', {
              className: 'btn btn-ghost btn-sm',
              onClick: onClose,
              style: { fontSize: '1.2rem', padding: '4px 10px' }
            }, '✕')
          )
        ),

        // Config Drawer Section (if expanded)
        showConfigModal && React.createElement('div', {
          style: {
            background: 'var(--bg-secondary)',
            borderBottom: '1px solid var(--border)',
            padding: '16px 24px',
            display: 'flex',
            flexDirection: 'column',
            gap: 12
          }
        },
          React.createElement('div', { style: { fontWeight: 700, fontSize: '0.88rem' } }, '⚙️ Replenishment & Forecast Parameters'),
          React.createElement('div', {
            style: {
              display: 'grid',
              gridTemplateColumns: 'repeat(auto-fit, minmax(130px, 1fr))',
              gap: 12
            }
          },
            React.createElement('div', null,
              React.createElement('label', { style: { fontSize: '0.72rem', color: 'var(--text-secondary)', display: 'block', marginBottom: 4 } }, 'Lead Time (Days)'),
              React.createElement('input', {
                type: 'number',
                className: 'form-control form-control-sm',
                value: configForm.leadTimeDays,
                onChange: (e) => setConfigForm({ ...configForm, leadTimeDays: e.target.value })
              })
            ),
            React.createElement('div', null,
              React.createElement('label', { style: { fontSize: '0.72rem', color: 'var(--text-secondary)', display: 'block', marginBottom: 4 } }, 'Review Period (Days)'),
              React.createElement('input', {
                type: 'number',
                className: 'form-control form-control-sm',
                value: configForm.reviewPeriodDays,
                onChange: (e) => setConfigForm({ ...configForm, reviewPeriodDays: e.target.value })
              })
            ),
            React.createElement('div', null,
              React.createElement('label', { style: { fontSize: '0.72rem', color: 'var(--text-secondary)', display: 'block', marginBottom: 4 } }, 'MOQ (Min Order)'),
              React.createElement('input', {
                type: 'number',
                className: 'form-control form-control-sm',
                value: configForm.minimumOrderQty,
                onChange: (e) => setConfigForm({ ...configForm, minimumOrderQty: e.target.value })
              })
            ),
            React.createElement('div', null,
              React.createElement('label', { style: { fontSize: '0.72rem', color: 'var(--text-secondary)', display: 'block', marginBottom: 4 } }, 'Pack Size Multiple'),
              React.createElement('input', {
                type: 'number',
                className: 'form-control form-control-sm',
                value: configForm.packSize,
                onChange: (e) => setConfigForm({ ...configForm, packSize: e.target.value })
              })
            ),
            React.createElement('div', null,
              React.createElement('label', { style: { fontSize: '0.72rem', color: 'var(--text-secondary)', display: 'block', marginBottom: 4 } }, 'Safety Stock Override'),
              React.createElement('input', {
                type: 'number',
                placeholder: 'Auto (Calculated)',
                className: 'form-control form-control-sm',
                value: configForm.safetyStockOverride,
                onChange: (e) => setConfigForm({ ...configForm, safetyStockOverride: e.target.value })
              })
            )
          ),
          React.createElement('div', { style: { display: 'flex', justifyContent: 'flex-end', gap: 8, marginTop: 4 } },
            React.createElement('button', { className: 'btn btn-ghost btn-xs', onClick: () => setShowConfigModal(false) }, 'Cancel'),
            React.createElement('button', { className: 'btn btn-primary btn-xs', onClick: handleSaveConfig }, 'Save Parameters')
          )
        ),

        // Body Content
        React.createElement('div', { className: 'forecast-drawer-body' },
          loading ? React.createElement('div', {
            style: { padding: 40, textAlign: 'center', color: 'var(--text-secondary)' }
          }, 'Loading Product Intelligence...') :

            React.createElement(React.Fragment, null,
              // 1. KPI Strip
              React.createElement('div', {
                style: {
                  display: 'grid',
                  gridTemplateColumns: 'repeat(auto-fit, minmax(120px, 1fr))',
                  gap: 12
                }
              },
                // Current Stock
                React.createElement('div', { className: 'card', style: { padding: '10px 14px' } },
                  React.createElement('div', { style: { fontSize: '0.72rem', color: 'var(--text-secondary)', fontWeight: 600 } }, 'Current Stock'),
                  React.createElement('div', { style: { fontSize: '1.25rem', fontWeight: 700, marginTop: 2 } }, fmtNum(insights.currentStock, 1)),
                  React.createElement('div', { style: { fontSize: '0.7rem', color: 'var(--text-secondary)' } }, `${insights.unit || 'pcs'}`)
                ),
                // Incoming PO
                React.createElement('div', { className: 'card', style: { padding: '10px 14px' } },
                  React.createElement('div', { style: { fontSize: '0.72rem', color: 'var(--text-secondary)', fontWeight: 600 } }, 'Incoming PO'),
                  React.createElement('div', { style: { fontSize: '1.25rem', fontWeight: 700, marginTop: 2, color: '#6366f1' } }, fmtNum(insights.incomingStock, 1)),
                  React.createElement('div', { style: { fontSize: '0.7rem', color: 'var(--text-secondary)' } }, 'Issued Orders')
                ),
                // 30D Forecast
                React.createElement('div', { className: 'card', style: { padding: '10px 14px' } },
                  React.createElement('div', { style: { fontSize: '0.72rem', color: 'var(--text-secondary)', fontWeight: 600 } }, '30D Demand'),
                  React.createElement('div', { style: { fontSize: '1.25rem', fontWeight: 700, marginTop: 2, color: '#8b5cf6' } }, fmtNum(insights.forecast30Days, 1)),
                  React.createElement('div', { style: { fontSize: '0.7rem', color: 'var(--text-secondary)' } }, 'Projected')
                ),
                // WASP
                React.createElement('div', { className: 'card', style: { padding: '10px 14px' } },
                  React.createElement('div', { style: { fontSize: '0.72rem', color: 'var(--text-secondary)', fontWeight: 600 } }, 'WASP (Avg Price)'),
                  React.createElement('div', { style: { fontSize: '1.25rem', fontWeight: 700, marginTop: 2, color: '#10b981' } },
                    insights.weightedAverageSellingPrice ? fmtCurrency(insights.weightedAverageSellingPrice) : 'N/A'
                  ),
                  React.createElement('div', { style: { fontSize: '0.7rem', color: 'var(--text-secondary)' } }, 'Realized')
                ),
                // Stock Coverage
                React.createElement('div', { className: 'card', style: { padding: '10px 14px' } },
                  React.createElement('div', { style: { fontSize: '0.72rem', color: 'var(--text-secondary)', fontWeight: 600 } }, 'Stock Coverage'),
                  React.createElement('div', { style: { fontSize: '1.25rem', fontWeight: 700, marginTop: 2 } },
                    insights.stockCoverageDays != null ? `${fmtNum(insights.stockCoverageDays, 0)} days` : 'N/A'
                  ),
                  React.createElement('div', { style: { fontSize: '0.7rem', color: 'var(--text-secondary)' } }, 'At Current Rate')
                ),
                // Confidence
                React.createElement('div', { className: 'card', style: { padding: '10px 14px' } },
                  React.createElement('div', { style: { fontSize: '0.72rem', color: 'var(--text-secondary)', fontWeight: 600 } }, 'Confidence'),
                  React.createElement('div', { style: { marginTop: 4 } },
                    React.createElement('span', { className: `badge-conf-${(insights.forecastConfidenceLevel || 'LOW').toLowerCase()}` },
                      `${insights.forecastConfidenceLevel || 'LOW'} (${fmtNum(insights.forecastConfidenceScore, 0)}%)`
                    )
                  ),
                  React.createElement('div', { style: { fontSize: '0.7rem', color: 'var(--text-secondary)', marginTop: 4 } },
                    trajectory ? (trajectory.selectedModel || 'Historical Mean') : 'Model'
                  )
                )
              ),

              // 2. Forecast Section & Native Chart
              React.createElement('div', { className: 'forecast-section-card' },
                React.createElement('div', {
                  style: { display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 10 }
                },
                  React.createElement('div', null,
                    React.createElement('h4', { style: { margin: 0, fontSize: '0.95rem', fontWeight: 700 } }, '📈 Demand Trajectory & Historical Velocity'),
                    React.createElement('div', { style: { fontSize: '0.76rem', color: 'var(--text-secondary)', marginTop: 2 } },
                      `Continuous statistical time-series model (${trajectory ? trajectory.selectedModel : 'Auto-selected'})`
                    )
                  ),
                  // Horizon Selector Buttons
                  React.createElement('div', { className: 'btn-group', style: { display: 'flex', gap: 4 } },
                    [30, 90, 180, 365].map(h =>
                      React.createElement('button', {
                        key: h,
                        className: `btn btn-xs ${selectedHorizon === h ? 'btn-primary' : 'btn-outline'}`,
                        onClick: () => setSelectedHorizon(h)
                      }, `${h}D`)
                    )
                  )
                ),

                // Chart Container
                React.createElement('div', { className: 'forecast-chart-wrapper' },
                  React.createElement(DemandForecastChart, {
                    historicalPoints: trends ? trends.points : [],
                    trajectoryPoints: trajectory ? trajectory.trajectory : [],
                    selectedHorizon: selectedHorizon,
                    confidenceLevel: insights.forecastConfidenceLevel,
                    confidenceScore: insights.forecastConfidenceScore
                  })
                )
              ),

              // 3. Restock Advisory & Action Box
              React.createElement('div', {
                className: 'forecast-section-card',
                style: {
                  border: insights.restockUrgency === 'OUT_OF_STOCK' || insights.restockUrgency === 'CRITICAL'
                    ? '1.5px solid #f59e0b' : '1px solid var(--border)'
                }
              },
                React.createElement('div', { style: { display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 10 } },
                  React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 10 } },
                    React.createElement('span', { style: { fontSize: '1.3rem' } }, '⚡'),
                    React.createElement('div', null,
                      React.createElement('h4', { style: { margin: 0, fontSize: '0.95rem', fontWeight: 700 } }, 'Smart Replenishment Advisory'),
                      React.createElement('div', { style: { fontSize: '0.75rem', color: 'var(--text-secondary)' } },
                        'Advisory replenishment based on lead time, demand velocity & safety stock'
                      )
                    )
                  ),
                  React.createElement('span', {
                    className: `badge-urgency-${(insights.restockUrgency || 'HEALTHY').toLowerCase().replace(/_/g, '-')}`
                  }, insights.restockUrgency || 'HEALTHY')
                ),

                // Restock Breakdown Grid
                explanation && React.createElement('div', {
                  style: {
                    display: 'grid',
                    gridTemplateColumns: 'repeat(auto-fit, minmax(140px, 1fr))',
                    gap: 10,
                    background: 'var(--bg-secondary)',
                    padding: '12px 14px',
                    borderRadius: 8,
                    fontSize: '0.78rem'
                  }
                },
                  React.createElement('div', null,
                    React.createElement('div', { style: { color: 'var(--text-secondary)' } }, 'Horizon Demand:'),
                    React.createElement('div', { style: { fontWeight: 700, marginTop: 2 } }, `${fmtNum(explanation.totalPlanningHorizonDemand, 1)} units`)
                  ),
                  React.createElement('div', null,
                    React.createElement('div', { style: { color: 'var(--text-secondary)' } }, 'Safety Stock:'),
                    React.createElement('div', { style: { fontWeight: 700, marginTop: 2 } }, `${fmtNum(explanation.safetyStock, 1)} units`)
                  ),
                  React.createElement('div', null,
                    React.createElement('div', { style: { color: 'var(--text-secondary)' } }, 'Target Stock Level:'),
                    React.createElement('div', { style: { fontWeight: 700, marginTop: 2 } }, `${fmtNum(explanation.targetStockLevel, 1)} units`)
                  ),
                  React.createElement('div', null,
                    React.createElement('div', { style: { color: 'var(--text-secondary)' } }, 'Net Position (Stock+PO):'),
                    React.createElement('div', { style: { fontWeight: 700, marginTop: 2 } }, `${fmtNum(explanation.netInventoryPosition, 1)} units`)
                  ),
                  React.createElement('div', null,
                    React.createElement('div', { style: { color: 'var(--text-secondary)' } }, 'Recommended Order:'),
                    React.createElement('div', { style: { fontWeight: 800, color: '#4f46e5', fontSize: '0.95rem', marginTop: 2 } },
                      `${fmtNum(explanation.finalRecommendedOrderQty, 0)} ${insights.unit || 'pcs'}`
                    )
                  )
                ),

                // Explanation Text
                explanation && explanation.explanationText && React.createElement('div', {
                  style: {
                    fontSize: '0.78rem',
                    color: 'var(--text-secondary)',
                    lineHeight: 1.45,
                    borderLeft: '3px solid #6366f1',
                    paddingLeft: 10
                  }
                }, explanation.explanationText),

                // Action Bar
                React.createElement('div', {
                  style: { display: 'flex', alignItems: 'center', justifyContent: 'flex-end', gap: 10, marginTop: 6 }
                },
                  React.createElement('button', {
                    className: 'btn btn-primary',
                    style: { display: 'flex', alignItems: 'center', gap: 6, fontWeight: 700 },
                    onClick: () => {
                      const qty = explanation ? explanation.finalRecommendedOrderQty : (insights ? insights.recommendedOrderQty : 1);
                      const safeQty = qty && Number(qty) > 0 ? Number(qty) : 1;
                      if (onUseRecommendation) {
                        onUseRecommendation(productId, safeQty);
                      } else {
                        window.dispatchEvent(new CustomEvent('billsoft:add-order-item', { detail: { productId: productId, quantity: safeQty } }));
                        window.dispatchEvent(new CustomEvent('billsoft:navigate', { detail: { page: 'firm', tab: 'inventory', inventoryTab: 'ORDER_PRODUCTS' } }));
                        if (onClose) onClose();
                      }
                    }
                  }, '⚡ Use Recommendation (Create PO)'),
                  React.createElement('button', {
                    className: 'btn btn-outline',
                    style: { display: 'flex', alignItems: 'center', gap: 6, fontWeight: 600 },
                    onClick: () => {
                      if (onViewSmartReorder) {
                        onViewSmartReorder();
                      } else {
                        window.dispatchEvent(new CustomEvent('billsoft:navigate-subtab', { detail: { page: 'firm', tab: 'inventory', inventoryTab: 'ORDER_PRODUCTS' } }));
                        window.dispatchEvent(new CustomEvent('billsoft:navigate', { detail: { page: 'firm', tab: 'inventory', inventoryTab: 'ORDER_PRODUCTS' } }));
                      }
                      if (onClose) onClose();
                    }
                  }, '⚡ Open Order Products')
                )
              ),

              // 4. Two-Column Analytics: Price & Sales Insights
              React.createElement('div', {
                style: {
                  display: 'grid',
                  gridTemplateColumns: 'repeat(auto-fit, minmax(280px, 1fr))',
                  gap: 16
                }
              },
                // Price Analytics Card
                React.createElement('div', { className: 'forecast-section-card' },
                  React.createElement('h4', { style: { margin: 0, fontSize: '0.9rem', fontWeight: 700 } }, '🏷️ Realized Price Economics'),
                  React.createElement('div', { style: { display: 'flex', flexDirection: 'column', gap: 8, fontSize: '0.8rem', marginTop: 4 } },
                    React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between' } },
                      React.createElement('span', { style: { color: 'var(--text-secondary)' } }, 'Current Listed Price:'),
                      React.createElement('span', { style: { fontWeight: 600 } }, fmtCurrency(insights.currentPrice))
                    ),
                    React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between' } },
                      React.createElement('span', { style: { color: 'var(--text-secondary)' } }, 'Weighted Avg Realized (WASP):'),
                      React.createElement('span', { style: { fontWeight: 700, color: '#10b981' } },
                        insights.weightedAverageSellingPrice ? fmtCurrency(insights.weightedAverageSellingPrice) : 'N/A'
                      )
                    ),
                    React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between' } },
                      React.createElement('span', { style: { color: 'var(--text-secondary)' } }, 'Lowest Historical Sold Price:'),
                      React.createElement('span', { style: { fontWeight: 600 } },
                        insights.minRealizedPrice ? fmtCurrency(insights.minRealizedPrice) : 'N/A'
                      )
                    ),
                    React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between' } },
                      React.createElement('span', { style: { color: 'var(--text-secondary)' } }, 'Highest Historical Sold Price:'),
                      React.createElement('span', { style: { fontWeight: 600 } },
                        insights.maxRealizedPrice ? fmtCurrency(insights.maxRealizedPrice) : 'N/A'
                      )
                    )
                  )
                ),

                // Sales & Demand History Card
                React.createElement('div', { className: 'forecast-section-card' },
                  React.createElement('h4', { style: { margin: 0, fontSize: '0.9rem', fontWeight: 700 } }, '📊 Lifetime Demand & Fulfillment'),
                  React.createElement('div', { style: { display: 'flex', flexDirection: 'column', gap: 8, fontSize: '0.8rem', marginTop: 4 } },
                    React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between' } },
                      React.createElement('span', { style: { color: 'var(--text-secondary)' } }, 'Gross Requested Units:'),
                      React.createElement('span', { style: { fontWeight: 600 } }, fmtNum(insights.grossUnitsSold, 1))
                    ),
                    React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between' } },
                      React.createElement('span', { style: { color: 'var(--text-secondary)' } }, 'Physically Fulfilled Units:'),
                      React.createElement('span', { style: { fontWeight: 600, color: '#10b981' } }, fmtNum(insights.fulfilledUnitsSold, 1))
                    ),
                    React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between' } },
                      React.createElement('span', { style: { color: 'var(--text-secondary)' } }, 'Stockout Shortage Units:'),
                      React.createElement('span', { style: { fontWeight: 600, color: '#ef4444' } }, fmtNum(insights.shortageUnits, 1))
                    ),
                    React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between' } },
                      React.createElement('span', { style: { color: 'var(--text-secondary)' } }, 'Sales Returned Units:'),
                      React.createElement('span', { style: { fontWeight: 600, color: '#d97706' } }, fmtNum(insights.returnedUnits, 1))
                    ),
                    React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between' } },
                      React.createElement('span', { style: { color: 'var(--text-secondary)' } }, 'Net Realized Revenue:'),
                      React.createElement('span', { style: { fontWeight: 700, color: 'var(--text-primary)' } }, fmtCurrency(insights.netSales))
                    ),
                    React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between' } },
                      React.createElement('span', { style: { color: 'var(--text-secondary)' } }, 'Distinct Named Customers:'),
                      React.createElement('span', { style: { fontWeight: 600 } }, insights.uniqueCustomerCount || 0)
                    )
                  )
                )
              ),

              // 5. Data Quality, Realization Tracking & Error Metrics Card (Phase E3)
              React.createElement('div', { className: 'forecast-section-card', style: { marginTop: 4 } },
                React.createElement('h4', { style: { margin: 0, fontSize: '0.9rem', fontWeight: 700 } }, '🛡️ Model Performance & Data Quality Audit'),
                React.createElement('div', {
                  style: {
                    display: 'grid',
                    gridTemplateColumns: 'repeat(auto-fit, minmax(160px, 1fr))',
                    gap: 12,
                    fontSize: '0.78rem',
                    background: 'var(--bg-secondary)',
                    padding: '10px 14px',
                    borderRadius: 8
                  }
                },
                  React.createElement('div', null,
                    React.createElement('div', { style: { color: 'var(--text-secondary)' } }, 'Historical WAPE Error:'),
                    React.createElement('div', { style: { fontWeight: 700, marginTop: 2, color: (explanation && explanation.wape != null && Number(explanation.wape) > 0.4) ? '#ef4444' : '#10b981' } },
                      (explanation && explanation.wape != null) ? `${(Number(explanation.wape) * 100).toFixed(1)}%` : 'Provisional (<14d)'
                    )
                  ),
                  React.createElement('div', null,
                    React.createElement('div', { style: { color: 'var(--text-secondary)' } }, 'Forecast RMSE:'),
                    React.createElement('div', { style: { fontWeight: 700, marginTop: 2 } },
                      (explanation && explanation.rmse != null) ? fmtNum(explanation.rmse, 2) : 'N/A'
                    )
                  ),
                  React.createElement('div', null,
                    React.createElement('div', { style: { color: 'var(--text-secondary)' } }, 'Forecast MAE:'),
                    React.createElement('div', { style: { fontWeight: 700, marginTop: 2 } },
                      (explanation && explanation.mae != null) ? fmtNum(explanation.mae, 2) : 'N/A'
                    )
                  ),
                  React.createElement('div', null,
                    React.createElement('div', { style: { color: 'var(--text-secondary)' } }, 'Confidence Status:'),
                    React.createElement('div', { style: { fontWeight: 700, marginTop: 2 } },
                      (insights && insights.forecastConfidenceLevel === 'PROVISIONAL') ? 'PROVISIONAL (New Item)' : `${insights.forecastConfidenceLevel || 'LOW'} (${fmtNum(insights.forecastConfidenceScore, 0)}%)`
                    )
                  )
                ),
                React.createElement('div', { style: { fontSize: '0.72rem', color: 'var(--text-secondary)', lineHeight: 1.35, marginTop: 4 } },
                  'Telemetry Note: Sales facts are updated incrementally upon invoice emission and cancellation. Out-of-stock periods are censored from ADI/CV² classification to prevent artificial intermittent demand skew.'
                )
              )
            )
        )
      )
    );
  }

  // ═══════════════════════════════════════════════════════════════════
  // 4. SMART REORDER QUEUE (Unified Dual-Signal Replenishment & PO Workspace)
  // ═══════════════════════════════════════════════════════════════════
  function SmartReorderView({ onOpenInsights, onPrefillPo }) {
    const [recommendations, setRecommendations] = useState([]);
    const [loading, setLoading] = useState(true);
    const [urgencyFilter, setUrgencyFilter] = useState('ALL');
    const [page, setPage] = useState(0);
    const [totalPages, setTotalPages] = useState(1);
    const [detailProductId, setDetailProductId] = useState(null);

    // Popover explanation dialog state
    const [infoModal, setInfoModal] = useState(null); // { type: 'FORECAST' | 'MIN_STOCK', item: rec }

    // Unified PO Creation Workspace State
    const [showOrderWorkspace, setShowOrderWorkspace] = useState(true);
    const [workspaceStep, setWorkspaceStep] = useState(1); // 1: Order Items & Configuration, 2: Review Orders by Vendor, 3: Completion Hub
    const [workspaceLoading, setWorkspaceLoading] = useState(false);
    const [orderExecuting, setOrderExecuting] = useState(false);

    // Catalog, Vendor & Category Data
    const [catalogProducts, setCatalogProducts] = useState([]);
    const [partiesList, setPartiesList] = useState([]);
    const [vendorHistory, setVendorHistory] = useState({});
    const [categoryList, setCategoryList] = useState([]);

    // Order Lines & Persistent Draft State
    const getOrderDraftKey = () => {
      try {
        const fid = (typeof localStorage !== 'undefined' && (localStorage.getItem('billsoft_active_firm_id') || localStorage.getItem('activeFirmId'))) || 'default';
        return `rupeecrm_order_draft_firm_${fid}`;
      } catch (e) {
        return 'rupeecrm_order_draft_firm_default';
      }
    };

    const [orderItems, setOrderItems] = useState(() => {
      try {
        if (typeof localStorage === 'undefined') return [];
        const raw = localStorage.getItem(getOrderDraftKey());
        if (!raw) return [];
        const parsed = JSON.parse(raw);
        return Array.isArray(parsed.items) ? parsed.items : [];
      } catch (e) {
        return [];
      }
    });
    const [draftSavedAt, setDraftSavedAt] = useState(null);
    const [forecastQtyOverrides, setForecastQtyOverrides] = useState({});
    const [createdPos, setCreatedPos] = useState([]);
    const [failedPos, setFailedPos] = useState([]);

    // Product Search Autocomplete inside workspace
    const [searchQuery, setSearchQuery] = useState('');
    const [showSearchDropdown, setShowSearchDropdown] = useState(false);
    const [supplierFilter, setSupplierFilter] = useState('ALL');
    const [showForecastDrawer, setShowForecastDrawer] = useState(false);

    // PO Options
    const [expectedDeliveryDate, setExpectedDeliveryDate] = useState(
      typeof BillsoftUtils !== 'undefined' && BillsoftUtils.futureDateStr ? BillsoftUtils.futureDateStr(7) : ''
    );
    const [orderNotes, setOrderNotes] = useState('Replenishment purchase order generated from Smart Reorder Queue.');
    const [hidePricesOnPo, setHidePricesOnPo] = useState(false);

    // Sub-Modal 1: Add Vendor (z-index 10050)
    const [showAddVendorModal, setShowAddVendorModal] = useState(false);
    const [targetVendorRowKey, setTargetVendorRowKey] = useState(null);
    const [savingVendor, setSavingVendor] = useState(false);
    const [vendorForm, setVendorForm] = useState({
      name: '',
      contactPerson: '',
      phone: '',
      email: '',
      gstin: '',
      address: ''
    });

    // Sub-Modal 2: Create New Product (z-index 10050)
    const [showCreateProductModal, setShowCreateProductModal] = useState(false);
    const [savingProduct, setSavingProduct] = useState(false);
    const [productForm, setProductForm] = useState({
      name: '',
      sku: '',
      barcode: '',
      category: '',
      unit: 'pcs',
      costPrice: '',
      price: '',
      hsnCode: '',
      gstPercentage: '0',
      minStockLevel: '5',
      preferredPartyId: '',
      description: ''
    });

    // Session duplicate tracker
    const [recentlyOrderedMap, setRecentlyOrderedMap] = useState({});

    // Forecast synchronisation state (mirrored from ForecastSyncService & backend status)
    const [syncing, setSyncing] = useState(() => (typeof window !== 'undefined' && window.ForecastSyncService ? window.ForecastSyncService.isSyncing() : false));
    const [syncStatus, setSyncStatus] = useState({
      inProgress: false,
      isFresh: true,
      isStalled: false,
      stage: 'COMPLETED',
      stageText: 'Forecasts up to date',
      progressPercent: 100,
      lastSyncCompletedAt: null,
      lastSyncStatus: 'COMPLETED',
      forecastsGenerated: 0,
      invoicesProcessed: 0,
      durationMs: 0
    });
    const [showSyncDetails, setShowSyncDetails] = useState(false);

    const [pageSize, setPageSize] = useState(25);
    const [totalElements, setTotalElements] = useState(0);

    // Load recommendations from backend
    const loadRecommendations = useCallback(() => {
      setLoading(true);
      API.forecast.getRecommendations({
        urgency: urgencyFilter,
        page: page,
        size: pageSize
      }).then(res => {
        const content = res.content || [];
        setRecommendations(content);
        setTotalPages(res.totalPages || Math.max(1, Math.ceil(content.length / pageSize)));
        setTotalElements(res.totalElements != null ? res.totalElements : content.length);
        setLoading(false);
      }).catch(err => {
        console.error('Failed to load replenishment recommendations:', err);
        setLoading(false);
      });
    }, [urgencyFilter, page, pageSize]);

    useEffect(() => {
      loadRecommendations();
    }, [loadRecommendations]);

    // Refresh sync status from backend
    const checkSyncStatus = useCallback(async () => {
      const activeFid = typeof API !== 'undefined' ? API.firmId : null;
      if (!activeFid || !API.forecast || typeof API.forecast.getSyncStatus !== 'function') return null;
      try {
        const dto = await API.forecast.getSyncStatus(activeFid);
        if (dto) {
          setSyncStatus(prev => ({ ...prev, ...dto }));
          setSyncing(Boolean(dto.inProgress));
          return dto;
        }
      } catch (e) {
        console.debug('Failed to check sync status:', e);
      }
      return null;
    }, []);

    // Initial sync status check on mount
    useEffect(() => {
      checkSyncStatus();
    }, [checkSyncStatus]);

    // Active polling while synchronisation is running
    useEffect(() => {
      if (!syncing) return;
      const interval = setInterval(async () => {
        const dto = await checkSyncStatus();
        if (dto && !dto.inProgress) {
          clearInterval(interval);
          loadRecommendations();
        }
      }, 1500);
      return () => clearInterval(interval);
    }, [syncing, checkSyncStatus, loadRecommendations]);

    // Synchronisation state and event listeners
    useEffect(() => {
      const handleSyncState = (e) => {
        if (e && e.detail) {
          const activeFid = typeof API !== 'undefined' ? API.firmId : null;
          if (!e.detail.firmId || String(e.detail.firmId) === String(activeFid)) {
            setSyncing(Boolean(e.detail.isSyncing));
            checkSyncStatus();
          }
        }
      };
      const handleSyncProgress = (e) => {
        if (e && e.detail && e.detail.status) {
          setSyncStatus(prev => ({ ...prev, ...e.detail.status }));
          setSyncing(Boolean(e.detail.status.inProgress));
        }
      };
      const handleForecastSynced = (e) => {
        try {
          checkSyncStatus();
          loadRecommendations();
        } catch (err) { }
      };
      window.addEventListener('billsoft:forecast-sync-state', handleSyncState);
      window.addEventListener('billsoft:forecast-sync-progress', handleSyncProgress);
      window.addEventListener('billsoft:forecast-synced', handleForecastSynced);
      return () => {
        window.removeEventListener('billsoft:forecast-sync-state', handleSyncState);
        window.removeEventListener('billsoft:forecast-sync-progress', handleSyncProgress);
        window.removeEventListener('billsoft:forecast-synced', handleForecastSynced);
      };
    }, [loadRecommendations, checkSyncStatus]);

    // Resync Forecasts button handler inside Smart Reorder Queue
    const handleResyncForecasts = async (e) => {
      if (e && e.stopPropagation) e.stopPropagation();
      if (syncing) {
        setShowSyncDetails(prev => !prev);
        return;
      }
      const activeFid = typeof API !== 'undefined' ? API.firmId : null;
      if (!activeFid) {
        if (typeof showToast === 'function') showToast('Active firm ID is required to sync forecasts.', 'error');
        return;
      }
      setSyncing(true);
      setSyncStatus(prev => ({
        ...prev,
        inProgress: true,
        stage: 'INITIALIZING',
        stageText: 'Checking freshness...',
        progressPercent: 10
      }));
      try {
        if (typeof window !== 'undefined' && window.ForecastSyncService) {
          await window.ForecastSyncService.triggerSync(activeFid, { isAutomatic: false, force: true });
        } else {
          const res = await API.forecast.adminSync(activeFid, { force: true, async: false });
          if (typeof showToast === 'function') {
            showToast(`Forecast sync complete: ${res.forecastsGenerated || 0} models computed.`, 'success');
          }
        }
        await checkSyncStatus();
        loadRecommendations();
      } catch (err) {
        console.error('Manual forecast sync error:', err);
        if (typeof showToast === 'function') {
          showToast('Failed to trigger forecast sync: ' + (err.message || 'Network error'), 'error');
        }
      } finally {
        setSyncing(false);
      }
    };

    // Ensure table rows never exceed pageSize even if backend returned an unpaginated array
    const displayedRecommendations = useMemo(() => {
      if (!recommendations || recommendations.length === 0) return [];
      if (totalPages > 1 && recommendations.length <= pageSize) {
        return recommendations;
      }
      const start = page * pageSize;
      return recommendations.slice(start, start + pageSize);
    }, [recommendations, page, pageSize, totalPages]);

    const effectiveTotalPages = useMemo(() => {
      if (totalPages > 1) return totalPages;
      if (recommendations && recommendations.length > pageSize) {
        return Math.ceil(recommendations.length / pageSize);
      }
      return Math.max(1, totalPages);
    }, [totalPages, recommendations, pageSize]);

    const effectiveTotalCount = totalElements || (recommendations ? recommendations.length : 0);
    const safePage = Math.max(0, page);
    const safeTotalPages = Math.max(1, effectiveTotalPages);
    const pageStartIndex = safePage * pageSize;
    const pageEndIndex = pageStartIndex + displayedRecommendations.length;

    useEffect(() => {
      const handlePoUpdated = (evt) => {
        try {
          loadRecommendations();
        } catch (e) { }
      };
      window.addEventListener('billsoft:po-updated', handlePoUpdated);
      return () => {
        window.removeEventListener('billsoft:po-updated', handlePoUpdated);
      };
    }, [loadRecommendations]);

    // Check if item is actionable (has positive recommended quantity and not recently ordered in current session)
    const isItemActionable = (r) => {
      const rId = r.productId || r.id;
      if (recentlyOrderedMap[rId]) return false;
      const recQty = Number(r.recommendedOrderQty || 0);
      return recQty > 0;
    };

    // Helper to format Reason label
    const formatReasonLabel = (reason) => {
      switch (reason) {
        case 'FORECAST':
          return '📊 Demand Forecast';
        case 'MINIMUM_STOCK':
          return '⚠️ Minimum Stock Rule';
        case 'BOTH':
          return 'Dual Signal';
        case 'HEALTHY':
          return 'Healthy';
        default:
          return reason || '📊 Demand Forecast';
      }
    };

    const getReasonBadgeStyle = (reason) => {
      switch (reason) {
        case 'FORECAST':
          return { background: 'rgba(99, 102, 241, 0.12)', color: '#4338ca', border: '1px solid rgba(99, 102, 241, 0.25)' };
        case 'MINIMUM_STOCK':
          return { background: 'rgba(245, 158, 11, 0.12)', color: '#b45309', border: '1px solid rgba(245, 158, 11, 0.25)' };
        case 'BOTH':
          return { background: 'rgba(16, 185, 129, 0.12)', color: '#047857', border: '1px solid rgba(16, 185, 129, 0.25)' };
        case 'HEALTHY':
        default:
          return { background: 'rgba(107, 114, 128, 0.12)', color: '#374151', border: '1px solid rgba(107, 114, 128, 0.2)' };
      }
    };

    // Helper to resolve vendor for a product (Product preferred vendor -> Vendor History -> Unassigned)
    const resolveVendorForProduct = (prodId, prod, parties, histMap) => {
      let resolvedPartyId = null;
      let provenance = 'UNASSIGNED';
      let provenanceDetail = 'No historical vendor found';

      if (prod && prod.preferredPartyId && parties.some(v => v.id === prod.preferredPartyId)) {
        resolvedPartyId = prod.preferredPartyId;
        provenance = 'PREFERRED';
        const vObj = parties.find(v => v.id === prod.preferredPartyId);
        provenanceDetail = `Preferred: ${vObj ? vObj.name : ''}`;
      } else if (histMap && histMap[prodId] && parties.some(v => v.id === histMap[prodId].partyId)) {
        resolvedPartyId = histMap[prodId].partyId;
        provenance = 'SMART';
        const vh = histMap[prodId];
        provenanceDetail = `From ${vh.lastPoNumber || 'past order'}${vh.lastPoDate ? ' (' + (typeof BillsoftUtils !== 'undefined' ? BillsoftUtils.formatDate(vh.lastPoDate) : vh.lastPoDate) + ')' : ''}`;
      }

      return { partyId: resolvedPartyId, provenance, provenanceDetail };
    };

    // Listen for external add-to-order events (from ProductDetailDrawer or ForecastDashboard)
    useEffect(() => {
      const handleExternalAddOrderItem = async (e) => {
        if (!e || !e.detail || !e.detail.productId) return;
        const pId = Number(e.detail.productId);
        const qty = Number(e.detail.quantity) > 0 ? Number(e.detail.quantity) : 1;

        setShowOrderWorkspace(true);
        setWorkspaceStep(1);

        try {
          let prods = catalogProducts;
          let parts = partiesList;
          let hist = vendorHistory;

          if (!prods || prods.length === 0) {
            const [fetchedProds, fetchedParts, fetchedHist] = await Promise.all([
              API.products.list(),
              API.parties.list(),
              API.purchaseOrders.getVendorHistory().catch(() => ({}))
            ]);
            prods = fetchedProds || [];
            parts = fetchedParts || [];
            hist = fetchedHist || {};
            setCatalogProducts(prods);
            setPartiesList(parts);
            setVendorHistory(hist);
            const cats = Array.from(new Set(prods.map(p => p.category).filter(Boolean))).sort();
            setCategoryList(cats);
          }

          const matchedProd = (prods || []).find(p => p.id === pId) || {};
          const { partyId, provenance, provenanceDetail } = resolveVendorForProduct(pId, matchedProd, parts || [], hist || {});
          const unitCost = matchedProd.costPrice != null && Number(matchedProd.costPrice) >= 0 ? Number(matchedProd.costPrice) : 0;

          setOrderItems(prev => {
            const existing = prev.find(it => it.productId === pId);
            if (existing) {
              return prev.map(it => it.productId === pId ? { ...it, orderQty: Number(it.orderQty || 0) + qty } : it);
            }
            const newItem = {
              _key: 'item_' + pId + '_' + Date.now(),
              productId: pId,
              name: matchedProd.name || `Product #${pId}`,
              hsnCode: matchedProd.hsnCode || '',
              sku: matchedProd.sku || '',
              unit: matchedProd.unit || 'pcs',
              orderQty: qty,
              unitCost: unitCost,
              gstPercentage: matchedProd.gstPercentage != null ? Number(matchedProd.gstPercentage) : 0,
              partyId: partyId,
              provenance: provenance,
              provenanceDetail: provenanceDetail,
              source: 'MANUAL'
            };
            return [...prev, newItem];
          });

          if (typeof showToast === 'function') {
            showToast(`Added "${matchedProd.name || 'Product'}" to order (${qty} units)`, 'success');
          }
        } catch (err) {
          console.error('Failed to add external item to order:', err);
        }
      };

      window.addEventListener('billsoft:add-order-item', handleExternalAddOrderItem);
      return () => window.removeEventListener('billsoft:add-order-item', handleExternalAddOrderItem);
    }, [catalogProducts, partiesList, vendorHistory]);

    // Open Unified PO Creation Workspace
    const handleOpenOrderWorkspace = async (prefillRec = null) => {
      setWorkspaceStep(1);
      setWorkspaceLoading(true);
      setShowOrderWorkspace(true);
      setSearchQuery('');
      setShowSearchDropdown(false);

      try {
        const [prods, parts, history] = await Promise.all([
          API.products.list(),
          API.parties.list(),
          API.purchaseOrders.getVendorHistory().catch(() => ({}))
        ]);

        const prodList = prods || [];
        const partyList = parts || [];
        const histMap = history || {};

        setCatalogProducts(prodList);
        setPartiesList(partyList);
        setVendorHistory(histMap);

        // Derive unique categories for new product creation
        const cats = Array.from(new Set(prodList.map(p => p.category).filter(Boolean))).sort();
        setCategoryList(cats);

        // If opened with a specific recommendation prefill
        if (prefillRec) {
          const pId = prefillRec.productId || prefillRec.id;
          const matchedProd = prodList.find(p => p.id === pId) || {};
          const { partyId, provenance, provenanceDetail } = resolveVendorForProduct(pId, matchedProd, partyList, histMap);
          const orderQty = prefillRec.recommendedOrderQty && Number(prefillRec.recommendedOrderQty) > 0
            ? Math.max(1, Math.round(Number(prefillRec.recommendedOrderQty)))
            : 1;
          const unitCost = matchedProd.costPrice != null && Number(matchedProd.costPrice) >= 0
            ? Number(matchedProd.costPrice)
            : (prefillRec.unitCost != null && Number(prefillRec.unitCost) >= 0 ? Number(prefillRec.unitCost) : 0);

          setOrderItems([{
            _key: 'item_' + pId + '_' + Date.now(),
            productId: pId,
            name: prefillRec.productName || matchedProd.name || `Product #${pId}`,
            hsnCode: prefillRec.hsnCode || matchedProd.hsnCode || '',
            sku: prefillRec.sku || matchedProd.sku || '',
            unit: prefillRec.unit || matchedProd.unit || 'pcs',
            orderQty: orderQty,
            unitCost: unitCost,
            gstPercentage: matchedProd.gstPercentage != null ? Number(matchedProd.gstPercentage) : 0,
            partyId: partyId,
            provenance: provenance,
            provenanceDetail: provenanceDetail,
            source: prefillRec.recommendationReason || 'FORECAST'
          }]);
        } else {
          setOrderItems([]);
        }
      } catch (err) {
        console.error('Failed to load catalog and vendor data:', err);
        if (typeof showToast === 'function') showToast('Failed to load catalog and vendor data', 'error');
      } finally {
        setWorkspaceLoading(false);
      }
    };

    // Add a recommendation to current order items
    const handleAddRecommendationToOrder = (rec) => {
      const pId = rec.productId || rec.id;
      const existing = orderItems.find(it => it.productId === pId);
      if (existing) {
        updateOrderItem(existing._key, { orderQty: Number(existing.orderQty || 1) + 1 });
        if (typeof showToast === 'function') showToast(`Increased quantity for ${rec.productName}`, 'info');
        return;
      }

      const matchedProd = catalogProducts.find(p => p.id === pId) || {};
      const { partyId, provenance, provenanceDetail } = resolveVendorForProduct(pId, matchedProd, partiesList, vendorHistory);
      const orderQty = rec.recommendedOrderQty && Number(rec.recommendedOrderQty) > 0
        ? Math.max(1, Math.round(Number(rec.recommendedOrderQty)))
        : 1;
      const unitCost = matchedProd.costPrice != null && Number(matchedProd.costPrice) >= 0
        ? Number(matchedProd.costPrice)
        : (rec.unitCost != null && Number(rec.unitCost) >= 0 ? Number(rec.unitCost) : 0);

      const newItem = {
        _key: 'item_' + pId + '_' + Date.now(),
        productId: pId,
        name: rec.productName || matchedProd.name || `Product #${pId}`,
        hsnCode: rec.hsnCode || matchedProd.hsnCode || '',
        sku: rec.sku || matchedProd.sku || '',
        unit: rec.unit || matchedProd.unit || 'pcs',
        orderQty: orderQty,
        unitCost: unitCost,
        gstPercentage: matchedProd.gstPercentage != null ? Number(matchedProd.gstPercentage) : 0,
        partyId: partyId,
        provenance: provenance,
        provenanceDetail: provenanceDetail,
        source: rec.recommendationReason || 'FORECAST'
      };

      setOrderItems(prev => [...prev, newItem]);
      if (typeof showToast === 'function') showToast(`Added "${rec.productName}" to order`, 'success');
    };

    // Add an existing catalog product manually
    const getActiveFirmKey = () => {
      try {
        const fid = (typeof localStorage !== 'undefined' && (localStorage.getItem('billsoft_active_firm_id') || localStorage.getItem('activeFirmId'))) || 'default';
        return `rupeecrm_supplier_pref_firm_${fid}`;
      } catch (e) {
        return 'rupeecrm_supplier_pref_firm_default';
      }
    };

    const getSavedSupplierPref = (productId) => {
      if (!productId) return null;
      try {
        const raw = typeof localStorage !== 'undefined' ? localStorage.getItem(getActiveFirmKey()) : null;
        if (!raw) return null;
        const map = JSON.parse(raw);
        return map && map[String(productId)] ? map[String(productId)] : null;
      } catch (e) {
        return null;
      }
    };

    const saveSupplierPref = (productId, partyId) => {
      if (!productId || !partyId) return;
      try {
        if (typeof localStorage === 'undefined') return;
        const key = getActiveFirmKey();
        const raw = localStorage.getItem(key);
        const map = raw ? JSON.parse(raw) : {};
        map[String(productId)] = partyId;
        localStorage.setItem(key, JSON.stringify(map));
      } catch (e) {
        // ignore storage quota errors
      }
    };

    // Load catalogProducts, partiesList, and vendorHistory on mount so search & vendor picker work immediately
    useEffect(() => {
      let cancelled = false;
      (async () => {
        try {
          const [prods, parts, history] = await Promise.all([
            API.products.list().catch(() => []),
            API.parties.list().catch(() => []),
            API.purchaseOrders.getVendorHistory().catch(() => ({}))
          ]);
          if (cancelled) return;
          const prodList = Array.isArray(prods) ? prods : (prods && Array.isArray(prods.content) ? prods.content : []);
          const partyList = Array.isArray(parts) ? parts : (parts && Array.isArray(parts.content) ? parts.content : []);
          setCatalogProducts(prodList);
          setPartiesList(partyList);
          setVendorHistory(history || {});
          const cats = Array.from(new Set(prodList.map(p => p.category).filter(Boolean))).sort();
          setCategoryList(cats);
        } catch (err) {
          console.warn('Failed to preload workspace dependencies:', err);
        }
      })();
      return () => { cancelled = true; };
    }, []);

    // Auto-persist orderItems draft per firm
    useEffect(() => {
      try {
        if (typeof localStorage === 'undefined') return;
        localStorage.setItem(getOrderDraftKey(), JSON.stringify({
          items: orderItems,
          savedAt: new Date().toISOString()
        }));
        const now = new Date();
        setDraftSavedAt(now.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' }));
      } catch (e) {
        // ignore storage quota errors
      }
    }, [orderItems]);

    const handleSaveDraftExplicit = () => {
      try {
        if (typeof localStorage !== 'undefined') {
          localStorage.setItem(getOrderDraftKey(), JSON.stringify({
            items: orderItems,
            savedAt: new Date().toISOString()
          }));
        }
        const now = new Date();
        setDraftSavedAt(now.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' }));
        if (typeof showToast === 'function') showToast(`Draft saved (${orderItems.length} item${orderItems.length === 1 ? '' : 's'})`, 'success');
      } catch (e) {
        if (typeof showToast === 'function') showToast('Unable to save draft locally', 'error');
      }
    };

    const handleClearDraft = () => {
      setOrderItems([]);
      setWorkspaceStep(1);
      try {
        if (typeof localStorage !== 'undefined') localStorage.removeItem(getOrderDraftKey());
      } catch (e) { }
      setDraftSavedAt(null);
      if (typeof showToast === 'function') showToast('Order draft cleared', 'info');
    };

    const handleAddCatalogProduct = (prod, overrideQty = null, fromForecast = false) => {
      if (!prod) return;
      const pId = prod.id;
      const existing = orderItems.find(it => String(it.productId) === String(pId));
      if (existing) {
        if (!fromForecast) {
          updateOrderItem(existing._key, { orderQty: Number(existing.orderQty || 1) + 1 });
          if (typeof showToast === 'function') showToast(`Increased quantity for ${prod.name}`, 'info');
        } else {
          if (typeof showToast === 'function') showToast(`${prod.name} is already in Order Items`, 'info');
        }
        setSearchQuery('');
        setShowSearchDropdown(false);
        return;
      }

      const rec = recommendations.find(r => (r.productId || r.id) === pId);
      const resolved = resolveVendorForProduct(pId, prod, partiesList, vendorHistory);
      const savedPrefId = getSavedSupplierPref(pId);
      const validSavedPref = savedPrefId && (partiesList || []).some(pt => String(pt.id) === String(savedPrefId));
      const partyId = validSavedPref ? savedPrefId : resolved.partyId;
      const provenance = validSavedPref ? 'REMEMBERED_PREFERENCE' : resolved.provenance;
      const provenanceDetail = validSavedPref ? 'Remembered supplier for this firm' : resolved.provenanceDetail;

      let orderQty = 1;
      let source = 'MANUAL';
      if (overrideQty != null && Number(overrideQty) > 0) {
        orderQty = Math.max(1, Math.round(Number(overrideQty)));
        source = fromForecast && rec ? (rec.recommendationReason || 'FORECAST') : 'MANUAL';
      } else if (rec && Number(rec.recommendedOrderQty || 0) > 0) {
        orderQty = Math.max(1, Math.round(Number(rec.recommendedOrderQty)));
        source = rec.recommendationReason || 'FORECAST';
      }

      const unitCost = prod.costPrice != null && Number(prod.costPrice) >= 0
        ? Number(prod.costPrice)
        : 0;

      const newItem = {
        _key: 'item_' + pId + '_' + Date.now(),
        productId: pId,
        name: prod.name,
        hsnCode: prod.hsnCode || '',
        sku: prod.sku || '',
        unit: prod.unit || 'pcs',
        orderQty: orderQty,
        unitCost: unitCost,
        gstPercentage: prod.gstPercentage != null ? Number(prod.gstPercentage) : 0,
        partyId: partyId,
        provenance: provenance,
        provenanceDetail: provenanceDetail,
        source: source
      };

      setOrderItems(prev => [...prev, newItem]);
      setSearchQuery('');
      setShowSearchDropdown(false);
      if (typeof showToast === 'function') showToast(`Added "${prod.name}" to order`, 'success');
    };

    const updateOrderItem = (itemKey, updates) => {
      setOrderItems(prev => prev.map(it => it._key === itemKey ? { ...it, ...updates } : it));
    };

    const removeOrderItem = (itemKey) => {
      setOrderItems(prev => prev.filter(it => it._key !== itemKey));
    };

    const handleVendorChange = (itemKey, partyIdStr) => {
      const parsedId = partyIdStr ? parseInt(partyIdStr, 10) : null;
      const vObj = partiesList.find(p => p.id === parsedId);
      const targetItem = orderItems.find(it => it._key === itemKey);
      if (targetItem && parsedId) saveSupplierPref(targetItem.productId, parsedId);
      updateOrderItem(itemKey, {
        partyId: parsedId,
        provenance: parsedId ? 'USER' : 'UNASSIGNED',
        provenanceDetail: parsedId ? `Assigned: ${vObj ? vObj.name : ''}` : 'No vendor assigned'
      });
    };

    // Filter catalog products for search autocomplete
    const filteredCatalog = useMemo(() => {
      if (!searchQuery.trim()) return catalogProducts.slice(0, 8);
      const q = searchQuery.toLowerCase().trim();
      return catalogProducts.filter(p =>
        (p.name || '').toLowerCase().includes(q) ||
        (p.sku || '').toLowerCase().includes(q) ||
        (p.barcode || '').toLowerCase().includes(q) ||
        (p.category || '').toLowerCase().includes(q)
      ).slice(0, 10);
    }, [catalogProducts, searchQuery]);

    // Recommendations available to add that are not already in orderItems
    const availableRecommendations = useMemo(() => {
      const addedIds = new Set(orderItems.map(it => it.productId));
      return recommendations.filter(r => {
        const rId = r.productId || r.id;
        return isItemActionable(r) && !addedIds.has(rId);
      });
    }, [recommendations, orderItems, recentlyOrderedMap]);

    // Group order items by vendor for Review and Generation
    const groupedVendorOrders = useMemo(() => {
      const groups = {};
      orderItems.forEach(it => {
        const pId = it.partyId || 'UNASSIGNED';
        if (!groups[pId]) {
          const partyObj = partiesList.find(p => p.id === it.partyId) || null;
          groups[pId] = {
            partyId: it.partyId,
            party: partyObj,
            partyName: partyObj ? partyObj.name : 'Unassigned Vendor',
            items: [],
            subtotal: 0,
            totalGst: 0,
            grandTotal: 0
          };
        }
        const qty = Number(it.orderQty) || 0;
        const cost = Number(it.unitCost) || 0;
        const gstPct = Number(it.gstPercentage) || 0;
        const lineTaxable = qty * cost;
        const lineGst = (lineTaxable * gstPct) / 100;
        const lineTotal = lineTaxable + lineGst;

        groups[pId].items.push({ ...it, lineTaxable, lineGst, lineTotal });
        groups[pId].subtotal += lineTaxable;
        groups[pId].totalGst += lineGst;
        groups[pId].grandTotal += lineTotal;
      });
      return Object.values(groups);
    }, [orderItems, partiesList]);

    const unassignedItems = useMemo(() => {
      return orderItems.filter(it => !it.partyId);
    }, [orderItems]);

    const totalOrderAmount = useMemo(() => {
      return groupedVendorOrders.reduce((sum, g) => sum + g.grandTotal, 0);
    }, [groupedVendorOrders]);

    // Proceed from Items to Review Step with validation
    const handleProceedToReview = () => {
      if (orderItems.length === 0) {
        if (typeof showToast === 'function') showToast('Please add at least one product to the order', 'error');
        return;
      }
      if (unassignedItems.length > 0) {
        if (typeof showToast === 'function') {
          showToast(`${unassignedItems.length} product(s) need a vendor before purchase orders can be created.`, 'error');
        }
        return;
      }
      // Check for zero or negative quantities
      const invalidQty = orderItems.find(it => !it.orderQty || Number(it.orderQty) <= 0);
      if (invalidQty) {
        if (typeof showToast === 'function') showToast(`Please specify a valid quantity for "${invalidQty.name}"`, 'error');
        return;
      }
      setWorkspaceStep(2);
    };

    // Execute Multi-Vendor Batch PO Creation with Independent Transaction & Failure Isolation
    const handleExecuteBatchPo = async (isRetry = false, customVendors = null) => {
      if (orderExecuting) return;
      const validVendors = customVendors || groupedVendorOrders.filter(g => g.partyId);
      if (validVendors.length === 0) {
        if (typeof showToast === 'function') showToast('No assigned vendors found.', 'error');
        return;
      }

      setOrderExecuting(true);
      try {
        const clientRequestId = 'req_smart_queue_' + Date.now() + '_' + Math.random().toString(36).substr(2, 9);
        const todayStr = (typeof BillsoftUtils !== 'undefined' && BillsoftUtils.todayStr)
          ? BillsoftUtils.todayStr()
          : BillsoftUtils.todayStr();

        const payload = {
          clientRequestId: clientRequestId,
          hidePricesOnPo: hidePricesOnPo,
          expectedDeliveryDate: expectedDeliveryDate || null,
          notes: orderNotes || 'Replenishment order from Order Products workspace.',
          retry: Boolean(isRetry),
          orders: validVendors.map(g => ({
            party: { id: g.partyId },
            partyId: g.partyId,
            poDate: todayStr,
            expectedDeliveryDate: expectedDeliveryDate || null,
            notes: orderNotes || 'Replenishment order from Order Products workspace.',
            hidePricesOnPo: hidePricesOnPo,
            status: 'ISSUED',
            items: g.items.map(it => ({
              productId: it.productId,
              productName: it.name,
              description: '',
              hsnCode: it.hsnCode || it.sku || '',
              quantity: Number(it.orderQty) || 1,
              unit: it.unit || 'pcs',
              unitPrice: Number(it.unitCost) || 0,
              discountValue: 0,
              gstPercent: Number(it.gstPercentage) || 0
            }))
          })),
          updatePreferredVendors: []
        };

        const res = await API.purchaseOrders.createBatch(payload);
        const posList = res.createdOrders || (Array.isArray(res) ? res : [res]);
        const failedList = res.failedOrders || [];

        setCreatedPos(prev => isRetry ? [...prev, ...posList] : posList);
        setFailedPos(failedList);
        setWorkspaceStep(3);

        // Update in-session duplicate prevention map
        const newOrderedMap = { ...recentlyOrderedMap };
        orderItems.forEach(it => {
          if (it.productId) {
            newOrderedMap[it.productId] = {
              orderQty: it.orderQty,
              poNumbers: posList.map(p => p.poNumber).filter(Boolean).join(', '),
              timestamp: Date.now()
            };
          }
        });
        setRecentlyOrderedMap(newOrderedMap);

        if (failedList.length === 0) {
          if (typeof showToast === 'function') {
            showToast(`Successfully created ${posList.length} Purchase Order(s) across ${validVendors.length} vendor(s)!`, 'success');
          }
        } else {
          if (typeof showToast === 'function') {
            showToast(`Created ${posList.length} PO(s); ${failedList.length} vendor order(s) failed. See failure details.`, 'warning');
          }
        }

        // Refresh recommendations
        loadRecommendations();
        window.dispatchEvent(new CustomEvent('billsoft:app-refresh'));
      } catch (err) {
        console.error('Batch PO execution failed:', err);
        if (typeof showToast === 'function') {
          showToast(err.message || 'Failed to create purchase orders', 'error');
        }
      } finally {
        setOrderExecuting(false);
      }
    };

    const handleRetryFailedOrders = () => {
      if (failedPos.length === 0) return;
      const failedPartyIds = new Set(failedPos.map(f => f.partyId));
      const retryGroups = groupedVendorOrders.filter(g => failedPartyIds.has(g.partyId));
      if (retryGroups.length > 0) {
        handleExecuteBatchPo(true, retryGroups);
      }
    };

    // Sub-Modal Handler: Quick Create Vendor
    const handleSaveNewVendor = async () => {
      if (!vendorForm.name.trim()) {
        if (typeof showToast === 'function') showToast('Vendor Name is required', 'error');
        return;
      }
      setSavingVendor(true);
      try {
        const body = {
          name: vendorForm.name.trim(),
          contactPerson: vendorForm.contactPerson || null,
          phone: vendorForm.phone || null,
          email: vendorForm.email || null,
          gstin: vendorForm.gstin || null,
          address: vendorForm.address || null,
          type: 'SUPPLIER'
        };
        const created = await API.parties.create(body);
        setPartiesList(prev => [created, ...prev]);

        if (targetVendorRowKey) {
          updateOrderItem(targetVendorRowKey, {
            partyId: created.id,
            provenance: 'USER',
            provenanceDetail: `Assigned newly created vendor: ${created.name}`
          });
        }
        setShowAddVendorModal(false);
        setVendorForm({ name: '', contactPerson: '', phone: '', email: '', gstin: '', address: '' });
        setTargetVendorRowKey(null);
        if (typeof showToast === 'function') showToast(`Created vendor "${created.name}"`, 'success');
      } catch (e) {
        if (typeof showToast === 'function') showToast(e.message || 'Failed to create vendor', 'error');
      } finally {
        setSavingVendor(false);
      }
    };

    // Sub-Modal Handler: Create New Real Product
    const handleSaveNewProduct = async () => {
      if (!productForm.name.trim()) {
        if (typeof showToast === 'function') showToast('Product Name is required', 'error');
        return;
      }
      if (!productForm.category.trim()) {
        if (typeof showToast === 'function') showToast('Category is required', 'error');
        return;
      }
      if (productForm.costPrice === '' || isNaN(Number(productForm.costPrice)) || Number(productForm.costPrice) < 0) {
        if (typeof showToast === 'function') showToast('Valid Purchase Cost is required', 'error');
        return;
      }

      setSavingProduct(true);
      try {
        const payload = {
          name: productForm.name.trim(),
          sku: productForm.sku ? productForm.sku.trim() : null,
          barcode: productForm.barcode ? productForm.barcode.trim() : null,
          category: productForm.category.trim(),
          unit: productForm.unit || 'pcs',
          costPrice: parseFloat(productForm.costPrice) || 0,
          price: productForm.price !== '' ? parseFloat(productForm.price) : (parseFloat(productForm.costPrice) || 0),
          hsnCode: productForm.hsnCode ? productForm.hsnCode.trim() : null,
          gstPercentage: parseFloat(productForm.gstPercentage) || 0,
          minStockLevel: productForm.minStockLevel !== '' ? parseInt(productForm.minStockLevel, 10) : 5,
          preferredPartyId: productForm.preferredPartyId ? parseInt(productForm.preferredPartyId, 10) : null,
          description: productForm.description ? productForm.description.trim() : null,
          stockQuantity: 0
        };

        const created = await API.products.create(payload);
        setCatalogProducts(prev => [created, ...prev]);

        // Add category to list if new
        if (!categoryList.includes(created.category)) {
          setCategoryList(prev => [...prev, created.category].sort());
        }

        // Automatically add to current order items
        const { partyId, provenance, provenanceDetail } = resolveVendorForProduct(created.id, created, partiesList, vendorHistory);
        const newItem = {
          _key: 'item_' + created.id + '_' + Date.now(),
          productId: created.id,
          name: created.name,
          sku: created.sku || '',
          unit: created.unit || 'pcs',
          orderQty: 1,
          unitCost: created.costPrice != null ? Number(created.costPrice) : 0,
          gstPercentage: created.gstPercentage != null ? Number(created.gstPercentage) : 0,
          partyId: partyId,
          provenance: provenance,
          provenanceDetail: provenanceDetail,
          source: 'MANUAL'
        };

        setOrderItems(prev => [...prev, newItem]);
        setShowCreateProductModal(false);
        setProductForm({
          name: '',
          sku: '',
          barcode: '',
          category: '',
          unit: 'pcs',
          costPrice: '',
          price: '',
          hsnCode: '',
          gstPercentage: '0',
          minStockLevel: '5',
          preferredPartyId: '',
          description: ''
        });

        if (typeof showToast === 'function') {
          showToast(`Created product "${created.name}" and added to order`, 'success');
        }
      } catch (e) {
        if (typeof showToast === 'function') showToast(e.message || 'Failed to create product', 'error');
      } finally {
        setSavingProduct(false);
      }
    };

    // Print and Download Handlers for Step 3
    const handlePrintAllPos = () => {
      if (createdPos.length === 0) return;
      const printWindow = window.open('', '_blank');
      if (!printWindow) {
        if (typeof showToast === 'function') showToast('Popup blocked. Please allow popups to print.', 'error');
        return;
      }

      printWindow.document.write(`
        <!DOCTYPE html>
        <html>
        <head>
          <title>Purchase Orders</title>
          <style>
            body { font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; margin: 0; padding: 20px; color: #111; }
            .po-container { page-break-after: always; padding: 20px; border: 1px solid #ddd; border-radius: 8px; margin-bottom: 30px; }
            .po-container:last-child { page-break-after: auto; }
            .po-header { display: flex; justify-content: space-between; border-bottom: 2px solid #333; padding-bottom: 12px; margin-bottom: 15px; }
            table { width: 100%; border-collapse: collapse; margin-top: 15px; }
            th, td { border: 1px solid #ddd; padding: 8px; text-align: left; font-size: 13px; }
            th { background-color: #f3f4f6; }
            .text-right { text-align: right; }
            @media print {
              body { padding: 0; }
              .po-container { border: none; margin: 0; padding: 0; }
            }
          </style>
        </head>
        <body>
          ${createdPos.map(po => `
            <div class="po-container">
              <div class="po-header">
                <div>
                  <h2 style="margin:0 0 4px 0;">PURCHASE ORDER</h2>
                  <div style="font-size:14px;font-weight:bold;color:#4f46e5;">${po.poNumber || 'PO'}</div>
                  <div style="font-size:12px;color:#666;">Date: ${typeof BillsoftUtils !== 'undefined' ? BillsoftUtils.formatDate(po.poDate) : (po.poDate || '')}</div>
                </div>
                <div style="text-align:right;">
                  <div style="font-size:12px;color:#666;">Vendor / Supplier</div>
                  <h3 style="margin:2px 0 0 0;">${po.partyName || (po.party ? po.party.name : '—')}</h3>
                  ${po.partyGstin ? `<div style="font-size:12px;">GSTIN: ${po.partyGstin}</div>` : ''}
                </div>
              </div>
              <table>
                <thead>
                  <tr>
                    <th style="width:40px;">#</th>
                    <th>Item & Description</th>
                    <th style="width:70px;text-align:center;">Qty</th>
                    <th style="width:70px;text-align:center;">Unit</th>
                    ${!po.hidePricesOnPo ? `
                      <th style="width:100px;text-align:right;">Unit Price</th>
                      <th style="width:70px;text-align:center;">GST %</th>
                      <th style="width:110px;text-align:right;">Total</th>
                    ` : ''}
                  </tr>
                </thead>
                <tbody>
                  ${(po.items || []).map((it, idx) => `
                    <tr>
                      <td>${idx + 1}</td>
                      <td><strong>${it.productName || (it.product ? it.product.name : '')}</strong></td>
                      <td style="text-align:center;">${it.quantity}</td>
                      <td style="text-align:center;">${it.unit || 'pcs'}</td>
                      ${!po.hidePricesOnPo ? `
                        <td style="text-align:right;">${typeof BillsoftUtils !== 'undefined' ? BillsoftUtils.formatCurrency(it.unitPrice || 0) : it.unitPrice}</td>
                        <td style="text-align:center;">${it.gstPercent || 0}%</td>
                        <td style="text-align:right;">${typeof BillsoftUtils !== 'undefined' ? BillsoftUtils.formatCurrency(it.totalAmount || 0) : it.totalAmount}</td>
                      ` : ''}
                    </tr>
                  `).join('')}
                </tbody>
              </table>
              ${!po.hidePricesOnPo ? `
                <div style="margin-top:15px;display:flex;justify-content:flex-end;">
                  <table style="width:260px;margin:0;">
                    <tr><td style="border:none;"><strong>Grand Total:</strong></td><td style="border:none;text-align:right;font-size:15px;font-weight:bold;color:#4f46e5;">${typeof BillsoftUtils !== 'undefined' ? BillsoftUtils.formatCurrency(po.totalAmount || 0) : po.totalAmount}</td></tr>
                  </table>
                </div>
              ` : '<div style="margin-top:15px;font-size:12px;color:#666;font-style:italic;">* Quantities only. Pricing columns omitted.</div>'}
            </div>
          `).join('')}
        </body>
        </html>
      `);
      printWindow.document.close();
      printWindow.focus();
      setTimeout(() => {
        printWindow.print();
      }, 500);
    };

    const handleDownloadCombinedPdf = async () => {
      const ids = createdPos.map(p => p.id);
      if (ids.length === 0) return;
      try {
        if (API.purchaseOrders && API.purchaseOrders.downloadBatchPdf) {
          const blob = await API.purchaseOrders.downloadBatchPdf(ids);
          if (typeof BillsoftUtils !== 'undefined' && BillsoftUtils.downloadBlob) {
            BillsoftUtils.downloadBlob(blob, `Combined_POs_${ids.length}_vendors.pdf`);
          }
        }
      } catch (err) {
        console.error('Failed to download combined PO PDF:', err);
        if (typeof showToast === 'function') showToast('Failed to download combined PDF', 'error');
      }
    };

    const handleDownloadZip = async () => {
      const ids = createdPos.map(p => p.id);
      if (ids.length === 0) return;
      try {
        if (API.purchaseOrders && API.purchaseOrders.downloadBatchZip) {
          const blob = await API.purchaseOrders.downloadBatchZip(ids);
          if (typeof BillsoftUtils !== 'undefined' && BillsoftUtils.downloadBlob) {
            BillsoftUtils.downloadBlob(blob, `PurchaseOrders_Bundle_${ids.length}_vendors.zip`);
          }
        }
      } catch (err) {
        console.error('Failed to download PO ZIP bundle:', err);
        if (typeof showToast === 'function') showToast('Failed to download ZIP bundle', 'error');
      }
    };

    const handleDownloadSinglePoPdf = async (po) => {
      if (!po || !po.id) return;
      try {
        if (API.purchaseOrders && API.purchaseOrders.downloadPdf) {
          const blob = await API.purchaseOrders.downloadPdf(po.id);
          if (typeof BillsoftUtils !== 'undefined' && BillsoftUtils.downloadBlob) {
            BillsoftUtils.downloadBlob(blob, `${po.poNumber || 'PO'}.pdf`);
          }
        }
      } catch (err) {
        console.error('Failed to download PO PDF:', err);
        if (typeof showToast === 'function') showToast('Failed to download PO PDF', 'error');
      }
    };

    // Keyboard navigation helper for Invoice-style table cells
    const handleCellKeyDown = (e, rowIndex, fieldName) => {
      if (e.key === 'Enter') {
        e.preventDefault();
        const nextRow = orderItems[rowIndex + 1];
        if (nextRow) {
          const nextInput = document.getElementById(`input_${fieldName}_${rowIndex + 1}`);
          if (nextInput) nextInput.focus();
        }
      }
    };

    return React.createElement('div', { style: { display: 'flex', flexDirection: 'column', gap: 12 } },
      !showOrderWorkspace && React.createElement(React.Fragment, null,
      // ═══════════════════════════════════════════════════════════════════
      // LAYER C: QUEUE HEADER & COHESIVE WORKSPACE CONTROLS
      // ═══════════════════════════════════════════════════════════════════
      React.createElement('div', { className: 'rcrm-reorder-header' },
        React.createElement('div', { className: 'rcrm-reorder-title-group' },
          React.createElement('div', { className: 'rcrm-reorder-title' },
            React.createElement('span', { style: { color: 'var(--accent-gold, #D4AF37)', fontSize: '1.1rem' } }, '⚡'),
            'Order Products & Replenishment Workspace'
          ),
          React.createElement('div', { className: 'rcrm-reorder-subtitle' },
            'Manual catalog search, demand forecasting recommendations & automated vendor purchase order generation'
          )
        ),

        // Action Group: Urgency Filters & Primary Action [ Order Products ]
        React.createElement('div', { className: 'rcrm-reorder-controls' },
          React.createElement('div', { className: 'rcrm-reorder-filters', role: 'group', 'aria-label': 'Urgency filters' },
            [
              { id: 'ALL', label: 'All' },
              { id: 'OUT_OF_STOCK', label: 'Out of Stock' },
              { id: 'CRITICAL', label: 'Critical' },
              { id: 'REORDER_NEEDED', label: 'Reorder Needed' },
              { id: 'HEALTHY', label: 'Healthy' }
            ].map(f =>
              React.createElement('button', {
                key: f.id,
                type: 'button',
                className: `rcrm-reorder-filter-btn ${urgencyFilter === f.id ? 'active' : ''}`,
                onClick: () => { setUrgencyFilter(f.id); setPage(0); }
              }, f.label)
            )
          ),

          // Unified Compact Progress Pill (Replaces competing status badge + resync button)
          React.createElement('div', {
            id: 'btn-resync-forecasts-queue',
            role: 'button',
            tabIndex: 0,
            disabled: syncing,
            title: 'Resync Forecasts — Click to view details or trigger manual sync',
            onClick: handleResyncForecasts,
            onMouseEnter: () => setShowSyncDetails(true),
            onMouseLeave: () => setShowSyncDetails(false),
            style: {
              position: 'relative',
              overflow: 'visible',
              display: 'inline-flex',
              alignItems: 'center',
              height: 32,
              minWidth: 175,
              borderRadius: 20,
              padding: '0 12px',
              fontSize: '0.78rem',
              fontWeight: 600,
              cursor: 'pointer',
              userSelect: 'none',
              background: 'var(--bg-card, #ffffff)',
              border: syncStatus.isStalled || syncStatus.lastSyncStatus === 'FAILED'
                ? '1px solid rgba(239, 68, 68, 0.4)'
                : syncing
                  ? '1px solid rgba(99, 102, 241, 0.4)'
                  : '1px solid rgba(16, 185, 129, 0.4)',
              boxShadow: '0 1px 2px rgba(0,0,0,0.04)',
              transition: 'border-color 0.2s ease, box-shadow 0.2s ease'
            }
          },
            // 1. Cohesive Left-to-Right Progress Fill Background
            React.createElement('div', {
              style: {
                position: 'absolute',
                top: 0,
                left: 0,
                bottom: 0,
                width: syncing ? `${Math.max(12, syncStatus.progressPercent || 25)}%` : '100%',
                borderRadius: 20,
                background: syncStatus.isStalled || syncStatus.lastSyncStatus === 'FAILED'
                  ? 'rgba(239, 68, 68, 0.14)'
                  : syncing
                    ? 'linear-gradient(to right, rgba(16, 185, 129, 0.26), rgba(16, 185, 129, 0.45))'
                    : 'rgba(16, 185, 129, 0.12)',
                transition: 'width 0.4s ease, background 0.3s ease',
                pointerEvents: 'none'
              }
            }),

            // 2. High-contrast Foreground Content
            React.createElement('div', {
              id: 'badge-forecast-sync-status',
              style: {
                position: 'relative',
                zIndex: 1,
                display: 'inline-flex',
                alignItems: 'center',
                gap: 6,
                width: '100%',
                justifyContent: 'center',
                color: syncStatus.isStalled || syncStatus.lastSyncStatus === 'FAILED'
                  ? '#b91c1c'
                  : syncing
                    ? '#065f46'
                    : '#047857'
              }
            },
              React.createElement('span', { style: { fontSize: '0.85rem' } },
                syncStatus.isStalled ? '⏸️' :
                  syncStatus.lastSyncStatus === 'FAILED' ? '⚠️' :
                    syncing ? '⏳' : '⚡'
              ),
              React.createElement('span', { style: { whiteSpace: 'nowrap' } },
                syncing
                  ? (syncStatus.stageText || 'Computing Forecasts...')
                  : syncStatus.isStalled
                    ? 'Forecast sync stalled'
                    : syncStatus.lastSyncStatus === 'FAILED'
                      ? 'Forecast sync failed'
                      : 'Forecasts up to date'
              )
            ),

            // 3. Compact Hover/Click Details Popover
            showSyncDetails && React.createElement('div', {
              style: {
                position: 'absolute',
                top: 'calc(100% + 6px)',
                right: 0,
                width: 260,
                zIndex: 9999,
                background: 'var(--bg-card, #ffffff)',
                border: '1px solid var(--border-color, #e2e8f0)',
                borderRadius: 8,
                padding: '10px 14px',
                boxShadow: '0 10px 25px -5px rgba(0, 0, 0, 0.12), 0 8px 10px -6px rgba(0, 0, 0, 0.08)',
                fontSize: '0.75rem',
                color: 'var(--text-primary, #1e293b)',
                pointerEvents: 'auto',
                lineHeight: 1.5
              },
              onClick: (e) => e.stopPropagation()
            },
              React.createElement('div', { style: { fontWeight: 700, marginBottom: 4, display: 'flex', justifyContent: 'space-between', alignItems: 'center' } },
                React.createElement('span', null, 'Forecast Sync Intelligence'),
                React.createElement('span', {
                  style: {
                    fontSize: '0.7rem',
                    padding: '2px 6px',
                    borderRadius: 4,
                    background: syncing ? '#e0e7ff' : (syncStatus.isFresh ? '#d1fae5' : '#fee2e2'),
                    color: syncing ? '#4338ca' : (syncStatus.isFresh ? '#065f46' : '#991b1b')
                  }
                }, syncing ? `${syncStatus.progressPercent || 0}%` : (syncStatus.isFresh ? 'Fresh (<6h)' : 'Stale'))
              ),
              React.createElement('div', { style: { color: 'var(--text-secondary, #64748b)', marginBottom: 2 } },
                'Stage: ',
                React.createElement('strong', { style: { color: 'var(--text-primary, #334155)' } }, syncStatus.stageText || syncStatus.stage || 'Ready')
              ),
              React.createElement('div', { style: { color: 'var(--text-secondary, #64748b)', marginBottom: 2 } },
                'Last Completed: ',
                React.createElement('strong', { style: { color: 'var(--text-primary, #334155)' } },
                  syncStatus.lastSyncCompletedAt
                    ? new Date(syncStatus.lastSyncCompletedAt).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })
                    : 'Not yet recorded'
                )
              ),
              syncStatus.forecastsGenerated > 0 && React.createElement('div', { style: { color: 'var(--text-secondary, #64748b)', marginBottom: 2 } },
                'Catalog Models: ',
                React.createElement('strong', { style: { color: 'var(--text-primary, #334155)' } }, `${syncStatus.forecastsGenerated} models`)
              ),
              React.createElement('div', { style: { marginTop: 8, display: 'flex', justifyContent: 'flex-end' } },
                React.createElement('button', {
                  type: 'button',
                  className: 'btn btn-outline',
                  style: { fontSize: '0.72rem', padding: '3px 8px' },
                  disabled: syncing,
                  onClick: (e) => {
                    setShowSyncDetails(false);
                    handleResyncForecasts(e);
                  }
                }, syncing ? 'Syncing...' : '🔄 Force Resync Now')
              )
            )
          ),

          // Single Unified Primary Action
          React.createElement('button', {
            id: 'btn-order-products',
            className: 'btn btn-primary',
            style: {
              fontWeight: 600,
              padding: '6px 14px',
              fontSize: '0.8125rem',
              display: 'inline-flex',
              alignItems: 'center',
              gap: 6
            },
            onClick: () => handleOpenOrderWorkspace(null)
          },
            React.createElement('span', null, '📋'),
            'Order Products'
          )
        )
      ),

      // ═══════════════════════════════════════════════════════════════════
      // LAYER D: RECOMMENDATIONS TABLE & STRUCTURED ROWS
      // ═══════════════════════════════════════════════════════════════════
      React.createElement('div', { className: 'rcrm-reorder-table-card' },
        React.createElement('div', { className: 'table-container', style: { overflowX: 'auto', width: '100%' } },
          React.createElement('table', { className: 'rcrm-reorder-table' },
            React.createElement('thead', null,
              React.createElement('tr', null,
                React.createElement('th', { style: { padding: '8px 12px', width: '28%' } }, 'Product / Identity'),
                React.createElement('th', { style: { textAlign: 'right', width: '13%' } }, 'Stock / Min'),
                React.createElement('th', { style: { textAlign: 'right', width: '10%' } }, 'Incoming PO'),
                React.createElement('th', { style: { textAlign: 'right', width: '16%' } }, 'Forecast / Threshold'),
                React.createElement('th', { style: { textAlign: 'right', width: '13%' } }, 'Final Rec'),
                React.createElement('th', { style: { textAlign: 'center', width: '20%', paddingRight: 12 } }, 'Action / Status')
              )
            ),
            React.createElement('tbody', null,
              loading ? React.createElement('tr', null,
                React.createElement('td', { colSpan: 6, style: { textAlign: 'center', padding: '28px 0', color: 'var(--text-secondary)' } },
                  'Loading replenishment recommendations...'
                )
              ) : displayedRecommendations.length === 0 ? React.createElement('tr', null,
                React.createElement('td', { colSpan: 6, style: { textAlign: 'center', padding: '28px 0', color: 'var(--text-secondary)' } },
                  'No products require replenishment under the selected filter.'
                )
              ) : displayedRecommendations.map(r => {
                const rId = r.productId || r.id;
                const isRecentlyOrdered = !!recentlyOrderedMap[rId];
                const actionable = isItemActionable(r);
                const urgency = r.urgencyStatus || 'HEALTHY';
                const urgencyClass = `badge-urgency-${urgency.toLowerCase().replace(/_/g, '-')}`;

                // Formatted display label for Urgency
                const urgencyLabel = {
                  'OUT_OF_STOCK': 'Out of Stock',
                  'CRITICAL': 'Critical',
                  'REORDER_NEEDED': 'Reorder Needed',
                  'HEALTHY': 'Healthy'
                }[urgency] || urgency;

                // Status Deduplication Logic per Section 5:
                // Only show secondary reason tag if it communicates distinct business context
                // When urgency is HEALTHY and reason is HEALTHY, do NOT show a duplicate second badge!
                const isHealthyDuplicate = (urgency === 'HEALTHY' && (r.recommendationReason === 'HEALTHY' || !r.recommendationReason));
                const showReason = !isHealthyDuplicate && r.recommendationReason;
                const reasonLabel = formatReasonLabel(r.recommendationReason);

                const currentPhysical = r.currentStock != null ? Number(r.currentStock) : 0;
                const incomingPo = r.incomingStock != null ? Number(r.incomingStock) : 0;
                const minStock = r.minStockLevel != null ? Number(r.minStockLevel) : 0;
                const forecastRec = r.forecastRecommendedQty != null ? Number(r.forecastRecommendedQty) : 0;
                const threshReq = r.thresholdRequirement != null ? Number(r.thresholdRequirement) : Math.max(0, minStock - (currentPhysical + incomingPo));
                const finalRec = r.recommendedOrderQty != null ? Number(r.recommendedOrderQty) : Math.max(forecastRec, threshReq);

                return React.createElement('tr', {
                  key: r.id || r.productId,
                  style: {
                    background: isRecentlyOrdered ? 'rgba(35, 75, 48, 0.04)' : undefined,
                    opacity: !actionable && !isRecentlyOrdered ? 0.85 : 1
                  }
                },
                  // Column 1: Product / Identity
                  React.createElement('td', { style: { padding: '6px 12px' } },
                    React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 6, flexWrap: 'wrap' } },
                      React.createElement('span', {
                        style: { fontWeight: 600, color: 'var(--text-primary)', fontSize: '0.83rem', lineHeight: 1.2 }
                      }, r.productName),
                      isRecentlyOrdered && React.createElement('span', {
                        style: {
                          background: 'rgba(35, 75, 48, 0.10)',
                          color: 'var(--primary, #234B30)',
                          fontSize: '0.62rem',
                          fontWeight: 700,
                          padding: '1px 5px',
                          borderRadius: 3,
                          letterSpacing: '0.02em',
                          lineHeight: 1.2
                        }
                      }, 'PO ISSUED')
                    ),
                    React.createElement('div', { style: { fontSize: '0.70rem', color: 'var(--text-secondary)', marginTop: 1, lineHeight: 1.15 } },
                      r.hsnCode ? `HSN: ${r.hsnCode}` : (r.sku ? `SKU: ${r.sku}` : `ID: #${r.productId}`)
                    )
                  ),

                  // Column 2: Current Physical Stock & Min Stock
                  React.createElement('td', { style: { textAlign: 'right', padding: '6px 12px' } },
                    React.createElement('div', {
                      style: {
                        fontWeight: 700,
                        fontSize: '0.84rem',
                        lineHeight: 1.2,
                        color: currentPhysical <= 0 ? '#B91C1C' : (currentPhysical < minStock ? '#B45309' : 'var(--text-primary)')
                      }
                    }, `${fmtNum(currentPhysical, 0)} ${r.unit || 'pcs'}`),
                    React.createElement('div', { style: { fontSize: '0.69rem', color: 'var(--text-secondary)', marginTop: 1, lineHeight: 1.15 } },
                      `Min: ${fmtNum(minStock, 0)}`
                    )
                  ),

                  // Column 3: Incoming ISSUED PO Stock
                  React.createElement('td', { style: { textAlign: 'right', padding: '6px 12px' } },
                    incomingPo > 0
                      ? React.createElement('div', { style: { display: 'flex', flexDirection: 'column', alignItems: 'flex-end', gap: 1 } },
                        React.createElement('span', { style: { fontWeight: 700, fontSize: '0.82rem', color: '#047857' } }, `+${fmtNum(incomingPo, 0)}`),
                        React.createElement('span', {
                          style: {
                            fontSize: '0.62rem',
                            fontWeight: 600,
                            color: '#047857',
                            background: 'rgba(16, 185, 129, 0.12)',
                            padding: '1px 4px',
                            borderRadius: 3
                          },
                          title: r.explanationText || 'Active Purchase Order pending delivery'
                        }, 'PO Issued')
                      )
                      : React.createElement('span', { style: { fontSize: '0.80rem', color: 'var(--text-tertiary, #9CA3AF)' } }, '—')
                  ),

                  // Column 4: Forecast Recommended & Threshold Required with compact info controls
                  React.createElement('td', { style: { textAlign: 'right', padding: '6px 12px' } },
                    React.createElement('div', { style: { display: 'flex', flexDirection: 'column', gap: 1, alignItems: 'flex-end' } },
                      React.createElement('div', { style: { display: 'inline-flex', alignItems: 'center', gap: 3, lineHeight: 1.2 } },
                        React.createElement('span', { style: { fontSize: '0.69rem', color: 'var(--text-secondary)' } }, 'FC:'),
                        React.createElement('span', { style: { fontWeight: 600, fontSize: '0.78rem', color: 'var(--text-primary)' } }, fmtNum(forecastRec, 0)),
                        React.createElement('button', {
                          type: 'button',
                          className: 'rcrm-reorder-info-btn',
                          title: 'View Forecast Demand Explanation',
                          onClick: () => setInfoModal({ type: 'FORECAST', item: r })
                        }, 'ℹ️')
                      ),
                      React.createElement('div', { style: { display: 'inline-flex', alignItems: 'center', gap: 3, lineHeight: 1.2 } },
                        React.createElement('span', { style: { fontSize: '0.69rem', color: 'var(--text-secondary)' } }, 'Min:'),
                        React.createElement('span', { style: { fontWeight: 600, fontSize: '0.78rem', color: threshReq > 0 ? '#B45309' : 'var(--text-secondary)' } }, fmtNum(threshReq, 0)),
                        React.createElement('button', {
                          type: 'button',
                          className: 'rcrm-reorder-info-btn',
                          title: 'View Minimum Stock Explanation',
                          onClick: () => setInfoModal({ type: 'MIN_STOCK', item: r })
                        }, 'ℹ️')
                      )
                    )
                  ),

                  // Column 5: Final Recommended
                  React.createElement('td', { style: { textAlign: 'right', padding: '6px 12px' } },
                    React.createElement('div', {
                      style: {
                        fontWeight: 700,
                        fontSize: '0.88rem',
                        lineHeight: 1.2,
                        color: finalRec > 0 ? 'var(--primary, #234B30)' : 'var(--text-secondary)'
                      }
                    }, finalRec > 0 ? `${fmtNum(finalRec, 0)} ${r.unit || 'pcs'}` : '0 pcs')
                  ),

                  // Column 6: Action & Status (Urgency + Clean Secondary Reason + Order/Insights CTAs)
                  React.createElement('td', { style: { textAlign: 'center', padding: '6px 12px' } },
                    React.createElement('div', { style: { display: 'flex', flexDirection: 'column', alignItems: 'center', gap: 3 } },
                      // Actions row
                      React.createElement('div', { style: { display: 'inline-flex', gap: 4, alignItems: 'center' } },
                        React.createElement('button', {
                          type: 'button',
                          className: 'btn btn-outline btn-xs',
                          style: { padding: '0 8px', fontSize: '0.70rem', height: 22, minHeight: 22, lineHeight: '20px' },
                          onClick: () => {
                            if (onOpenInsights) onOpenInsights(r.productId);
                            else setDetailProductId(r.productId);
                          }
                        }, 'Insights'),
                        React.createElement('button', {
                          type: 'button',
                          className: 'btn btn-primary btn-xs',
                          style: { fontWeight: 600, padding: '0 8px', fontSize: '0.70rem', height: 22, minHeight: 22, lineHeight: '20px' },
                          disabled: isRecentlyOrdered || !actionable,
                          onClick: () => handleOpenOrderWorkspace(r)
                        }, isRecentlyOrdered ? 'Ordered' : '+ Order')
                      ),
                      // Status row (Deduplicated & consistent)
                      React.createElement('div', { style: { display: 'inline-flex', gap: 3, alignItems: 'center', flexWrap: 'wrap', justifyContent: 'center' } },
                        React.createElement('span', { className: urgencyClass }, urgencyLabel),
                        showReason && React.createElement('span', {
                          style: {
                            fontSize: '0.64rem',
                            fontWeight: 600,
                            padding: '1px 6px',
                            borderRadius: 4,
                            lineHeight: 1.2,
                            ...getReasonBadgeStyle(r.recommendationReason)
                          },
                          title: r.recommendationReason === 'FORECAST' ? 'Demand forecast over planning horizon exceeds current inventory'
                            : (r.recommendationReason === 'MINIMUM_STOCK' ? 'Inventory below minimum configured threshold'
                              : 'Both forecast and minimum stock rule triggered reorder')
                        }, reasonLabel)
                      )
                    )
                  )
                );
              })
            )
          )
        ),

        // Docked Pagination Footer for Smart Reorder Queue
        React.createElement('div', { className: 'rcrm-reorder-pagination' },
          React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 12, flexWrap: 'wrap' } },
            React.createElement('span', null,
              effectiveTotalCount > 0
                ? `Showing ${pageStartIndex + 1}–${Math.min(pageEndIndex, effectiveTotalCount)} of ${effectiveTotalCount} recommendations (Page ${safePage + 1} of ${safeTotalPages})`
                : 'No replenishment items'
            ),
            React.createElement('div', { className: 'rcrm-reorder-size-pills' },
              React.createElement('span', { style: { marginRight: 2 } }, 'Per page:'),
              [25, 50, 100].map(sz =>
                React.createElement('button', {
                  key: sz,
                  type: 'button',
                  className: `rcrm-reorder-size-btn ${pageSize === sz ? 'active' : ''}`,
                  onClick: () => { setPageSize(sz); setPage(0); }
                }, sz)
              )
            )
          ),
          React.createElement('div', { style: { display: 'flex', gap: 6, alignItems: 'center' } },
            React.createElement('button', {
              type: 'button',
              className: 'btn btn-xs btn-outline',
              disabled: safePage <= 0,
              onClick: () => setPage(p => Math.max(0, p - 1))
            }, '◀ Prev'),
            React.createElement('span', { style: { fontWeight: 600, padding: '0 4px', fontSize: '0.8rem' } }, `${safePage + 1} / ${safeTotalPages}`),
            React.createElement('button', {
              type: 'button',
              className: 'btn btn-xs btn-outline',
              disabled: safePage >= safeTotalPages - 1,
              onClick: () => setPage(p => p + 1)
            }, 'Next ▶')
          )
        )
      ),

      // ═══════════════════════════════════════════════════════════════════
      // COMPACT EXPLANATION POPOVER DIALOG
      // ═══════════════════════════════════════════════════════════════════
      infoModal && React.createElement('div', {
        className: 'modal-overlay',
        style: { zIndex: 10030 },
        onClick: () => setInfoModal(null)
      },
        React.createElement('div', {
          className: 'modal-content card',
          style: { maxWidth: 420, width: '92%', margin: '120px auto', padding: 20 },
          onClick: e => e.stopPropagation()
        },
          React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 12 } },
            React.createElement('h4', { style: { margin: 0, fontSize: '1rem', fontWeight: 700, color: 'var(--text-primary)' } },
              infoModal.type === 'FORECAST' ? 'Forecast Recommendation' : 'Minimum Stock Requirement'
            ),
            React.createElement('button', {
              style: { background: 'none', border: 'none', fontSize: '1.1rem', cursor: 'pointer' },
              onClick: () => setInfoModal(null)
            }, '✕')
          ),

          React.createElement('div', { style: { fontSize: '0.85rem', lineHeight: 1.5, color: 'var(--text-secondary)' } },
            React.createElement('div', { style: { fontWeight: 600, color: 'var(--text-primary)', marginBottom: 6 } },
              infoModal.item.productName
            ),
            infoModal.type === 'FORECAST' ? (
              React.createElement('div', null,
                React.createElement('p', { style: { margin: '0 0 10px 0' } },
                  'Based on historical sales demand, forecast horizon, lead time and safety stock.'
                ),
                React.createElement('div', { style: { background: 'var(--bg-secondary)', padding: '10px 12px', borderRadius: 6, fontSize: '0.8rem', display: 'flex', flexDirection: 'column', gap: 4 } },
                  React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between' } },
                    React.createElement('span', null, 'Forecast Recommended:'),
                    React.createElement('strong', { style: { color: '#4f46e5' } }, `${fmtNum(infoModal.item.forecastRecommendedQty || 0, 0)} ${infoModal.item.unit || 'pcs'}`)
                  ),
                  (infoModal.item.incomingStock > 0) && React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', color: '#047857' } },
                    React.createElement('span', null, 'Incoming POs (Issued):'),
                    React.createElement('strong', null, `+${fmtNum(infoModal.item.incomingStock, 0)} ${infoModal.item.unit || 'pcs'}`)
                  ),
                  React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between' } },
                    React.createElement('span', null, '30-Day Demand:'),
                    React.createElement('strong', null, fmtNum(infoModal.item.forecast30d || 0, 1))
                  ),
                  React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between' } },
                    React.createElement('span', null, 'Expected Stock-out:'),
                    React.createElement('strong', null, infoModal.item.expectedStockoutDate || 'Healthy')
                  )
                )
              )
            ) : (
              React.createElement('div', null,
                React.createElement('div', { style: { background: 'var(--bg-secondary)', padding: '10px 12px', borderRadius: 6, fontSize: '0.8rem', display: 'flex', flexDirection: 'column', gap: 6 } },
                  React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between' } },
                    React.createElement('span', null, 'Current Physical Stock:'),
                    React.createElement('strong', null, fmtNum(infoModal.item.currentStock || 0, 0))
                  ),
                  React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between' } },
                    React.createElement('span', null, 'Incoming ISSUED PO:'),
                    React.createElement('strong', { style: { color: '#6366f1' } }, fmtNum(infoModal.item.incomingStock || 0, 0))
                  ),
                  React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', borderTop: '1px solid var(--border)', paddingTop: 4 } },
                    React.createElement('span', null, 'Net Inventory:'),
                    React.createElement('strong', null, fmtNum((infoModal.item.currentStock || 0) + (infoModal.item.incomingStock || 0), 0))
                  ),
                  React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between' } },
                    React.createElement('span', null, 'Configured Minimum Stock:'),
                    React.createElement('strong', null, fmtNum(infoModal.item.minStockLevel || 0, 0))
                  ),
                  React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', borderTop: '1px solid var(--border)', paddingTop: 4 } },
                    React.createElement('span', null, 'Additional Required:'),
                    React.createElement('strong', { style: { color: '#d97706' } }, `${fmtNum(infoModal.item.thresholdRequirement || 0, 0)} ${infoModal.item.unit || 'pcs'}`)
                  )
                )
              )
            ),
            infoModal.item.explanationText && React.createElement('div', {
              style: { marginTop: 10, padding: '8px 10px', borderRadius: 6, background: 'var(--bg-secondary)', fontSize: '0.72rem', color: 'var(--text-secondary)', lineHeight: 1.35, border: '1px solid var(--border)' }
            }, infoModal.item.explanationText)
          ),

          React.createElement('div', { style: { display: 'flex', justifyContent: 'flex-end', marginTop: 16 } },
            React.createElement('button', {
              className: 'btn btn-outline btn-sm',
              onClick: () => setInfoModal(null)
            }, 'Close')
          )
        )
      ),
      ),

      // ═══════════════════════════════════════════════════════════════════
      // EMBEDDED FULL-PAGE ORDER CREATION WORKSPACE
      // ═══════════════════════════════════════════════════════════════════
      showOrderWorkspace && React.createElement('div', {
        className: 'card order-products-fullscreen-workspace',
        style: { width: '100%', minHeight: 'calc(100vh - 150px)', borderRadius: 12, padding: 0, overflow: 'hidden', display: 'flex', flexDirection: 'column', border: '1px solid var(--border)' }
      },
          // Modal Header
          React.createElement('div', {
            style: {
              padding: '16px 24px',
              borderBottom: '1px solid var(--border)',
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'space-between',
              background: 'var(--bg-secondary)'
            }
          },
            React.createElement('div', null,
              React.createElement('h3', { style: { margin: 0, fontSize: '1.25rem', fontWeight: 700 } },
                workspaceStep === 1 ? 'Create Purchase Orders' :
                  (workspaceStep === 2 ? 'Review Purchase Orders' : 'Purchase Orders Created')
              ),
              React.createElement('div', { style: { fontSize: '0.78rem', color: 'var(--text-secondary)', marginTop: 2 } },
                workspaceStep === 1 ? 'Select recommendations or add catalog items, configure quantities, and verify suppliers.' :
                  (workspaceStep === 2 ? 'Multi-vendor summary. Confirm order details before generating official purchase orders.' :
                    'Official Purchase Orders created and issued successfully.')
              )
            ),

            React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 12 } },
              draftSavedAt && React.createElement('span', {
                id: 'order-draft-saved-indicator',
                style: { fontSize: '0.75rem', color: 'var(--text-secondary)', fontWeight: 500 }
              }, `Draft saved • ${draftSavedAt}`),
              workspaceStep === 1 && React.createElement('button', {
                id: 'btn-save-order-draft',
                type: 'button',
                className: 'btn btn-sm btn-outline',
                onClick: handleSaveDraftExplicit
              }, 'Save as Draft'),
              workspaceStep === 1 && orderItems.length > 0 && React.createElement('button', {
                id: 'btn-clear-order-draft',
                type: 'button',
                className: 'btn btn-sm btn-ghost',
                style: { color: '#dc2626' },
                onClick: handleClearDraft
              }, 'Clear Draft'),
              // Stepper indicator
              React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 8, fontSize: '0.8rem', fontWeight: 600 } },
                React.createElement('span', { style: { color: workspaceStep === 1 ? '#4f46e5' : 'var(--text-secondary)' } }, '1. Items & Vendors'),
                React.createElement('span', { style: { color: 'var(--border)' } }, '→'),
                React.createElement('span', { style: { color: workspaceStep === 2 ? '#4f46e5' : 'var(--text-secondary)' } }, '2. Review Orders'),
                React.createElement('span', { style: { color: 'var(--border)' } }, '→'),
                React.createElement('span', { style: { color: workspaceStep === 3 ? '#4f46e5' : 'var(--text-secondary)' } }, '3. Completion')
              )
            )
          ),

          // Modal Scrollable Body
          React.createElement('div', { style: { padding: '20px 24px', overflowY: 'auto', flex: 1 } },
            workspaceLoading ? (typeof RupeeCRMLoader !== 'undefined' ? React.createElement(RupeeCRMLoader, { message: 'Loading catalog and vendor profiles...', size: 56, style: { minHeight: 220 } }) : React.createElement('div', { style: { textAlign: 'center', padding: '60px 0' } },
              React.createElement('div', { className: 'spinner', style: { margin: '0 auto 12px' } }),
              React.createElement('div', { style: { color: 'var(--text-secondary)' } }, 'Loading catalog and vendor profiles...')
            )) : (
              workspaceStep === 1 ? React.createElement(React.Fragment, null,
                // Top Search Bar + Create New Product Action
                React.createElement('div', { style: { display: 'flex', gap: 12, alignItems: 'center', marginBottom: 18 } },
                  React.createElement('div', { style: { position: 'relative', flex: 1 } },
                    React.createElement('input', {
                      className: 'input w-full',
                      style: { fontSize: '0.9rem', padding: '8px 12px' },
                      placeholder: 'Search products, HSN/SAC or barcode...',
                      value: searchQuery,
                      onFocus: () => setShowSearchDropdown(true),
                      onChange: e => { setSearchQuery(e.target.value); setShowSearchDropdown(true); }
                    }),
                    showSearchDropdown && React.createElement('div', {
                      className: 'autocomplete-dropdown',
                      style: {
                        position: 'absolute',
                        top: 'calc(100% + 4px)',
                        left: 0,
                        right: 0,
                        maxHeight: 260,
                        background: 'var(--bg-card)',
                        border: '1px solid var(--border)',
                        borderRadius: 8,
                        boxShadow: '0 8px 24px rgba(0,0,0,0.15)',
                        zIndex: 100,
                        overflowY: 'auto'
                      }
                    },
                      filteredCatalog.length === 0 ? (
                        React.createElement('div', { style: { padding: '12px 16px', fontSize: '0.85rem', color: 'var(--text-secondary)' } },
                          'No matching products in catalog. Click "Create New Product" to add a new item.'
                        )
                      ) : (
                        filteredCatalog.map(p => {
                          const recFound = recommendations.find(r => (r.productId || r.id) === p.id);
                          const hasRec = recFound && Number(recFound.recommendedOrderQty || 0) > 0;
                          return React.createElement('div', {
                            key: p.id,
                            style: {
                              padding: '10px 14px',
                              borderBottom: '1px solid var(--border)',
                              cursor: 'pointer',
                              display: 'flex',
                              justifyContent: 'space-between',
                              alignItems: 'center'
                            },
                            onMouseEnter: e => e.currentTarget.style.background = 'var(--bg-hover)',
                            onMouseLeave: e => e.currentTarget.style.background = 'transparent',
                            onClick: () => handleAddCatalogProduct(p)
                          },
                            React.createElement('div', null,
                              React.createElement('div', { style: { fontWeight: 600, fontSize: '0.88rem' } }, p.name),
                              React.createElement('div', { style: { fontSize: '0.72rem', color: 'var(--text-secondary)' } },
                                `${p.hsnCode ? `HSN: ${p.hsnCode} • ` : (p.sku ? `SKU: ${p.sku} • ` : '')}Category: ${p.category || 'General'} • Cost: ${fmtCurrency(p.costPrice || 0)}`
                              )
                            ),
                            React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 8 } },
                              hasRec ? React.createElement('span', {
                                style: { fontSize: '0.72rem', fontWeight: 700, color: '#4f46e5', background: 'rgba(99, 102, 241, 0.1)', padding: '2px 6px', borderRadius: 4 }
                              }, `Rec: ${Math.round(recFound.recommendedOrderQty)}`) : null,
                              React.createElement('span', { style: { fontSize: '0.82rem', fontWeight: 600, color: 'var(--primary)' } }, '+ Add')
                            )
                          );
                        })
                      )
                    )
                  ),
                  React.createElement('select', {
                    id: 'order-workspace-supplier-filter',
                    className: 'input',
                    style: { width: 190, fontSize: '0.85rem', padding: '8px 10px' },
                    value: supplierFilter,
                    onChange: e => setSupplierFilter(e.target.value)
                  },
                    React.createElement('option', { value: 'ALL' }, 'All Suppliers'),
                    (partiesList || []).map(p => React.createElement('option', { key: p.id, value: String(p.id) }, p.name))
                  ),
                  React.createElement('button', {
                    id: 'btn-add-from-forecast',
                    className: 'btn btn-secondary',
                    style: { whiteSpace: 'nowrap', fontSize: '0.85rem', padding: '8px 14px' },
                    onClick: () => setShowForecastDrawer(v => !v)
                  }, showForecastDrawer ? 'Hide Forecast' : 'Add from Forecast'),

                  // Create New Product Button
                  React.createElement('button', {
                    id: 'btn-create-new-product',
                    className: 'btn btn-outline',
                    style: { fontWeight: 600, whiteSpace: 'nowrap', display: 'flex', alignItems: 'center', gap: 6 },
                    onClick: () => setShowCreateProductModal(true)
                  }, '+ Create New Product')
                ),

                showForecastDrawer && React.createElement('div', {
                  id: 'order-forecast-drawer',
                  className: 'card',
                  style: { marginBottom: 16, padding: 14, border: '1px solid var(--border)', background: 'var(--bg-secondary)', borderRadius: 8 }
                },
                  React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 10 } },
                    React.createElement('div', { style: { fontWeight: 700, fontSize: '0.9rem' } },
                      `Forecast Replenishment Recommendations (${availableRecommendations.length})`
                    ),
                    availableRecommendations.length > 0 && React.createElement('button', {
                      className: 'btn btn-sm btn-primary',
                      onClick: () => {
                        availableRecommendations.forEach(r => {
                          const pId = r.productId || r.id;
                          const prod = (catalogProducts || []).find(c => c.id === pId) || { id: pId, name: r.productName || r.name, sku: r.sku, unit: r.unit || 'pcs', costPrice: r.costPrice || 0 };
                          const qtyVal = forecastQtyOverrides[pId] != null ? forecastQtyOverrides[pId] : Math.max(1, Math.round(Number(r.recommendedOrderQty || 1)));
                          handleAddCatalogProduct(prod, qtyVal, true);
                        });
                        setShowForecastDrawer(false);
                      }
                    }, 'Add All Recommended')
                  ),
                  availableRecommendations.length === 0 ? React.createElement('div', { style: { fontSize: '0.82rem', color: 'var(--text-secondary)' } }, 'All actionable forecast recommendations are already in your order draft.') :
                    React.createElement('div', { style: { maxHeight: 240, overflowY: 'auto', display: 'grid', gap: 6 } },
                      availableRecommendations.map(r => {
                        const pId = r.productId || r.id;
                        const prod = (catalogProducts || []).find(c => c.id === pId) || { id: pId, name: r.productName || r.name, sku: r.sku, unit: r.unit || 'pcs', costPrice: r.costPrice || 0 };
                        const defaultQty = Math.max(1, Math.round(Number(r.recommendedOrderQty || 1)));
                        const displayQty = forecastQtyOverrides[pId] != null ? forecastQtyOverrides[pId] : defaultQty;
                        const urgency = (r.urgency || (Number(r.currentStock || 0) <= 0 ? 'OUT_OF_STOCK' : 'REORDER_NEEDED')).replace(/_/g, ' ');
                        return React.createElement('div', {
                          key: pId,
                          style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 10, padding: '8px 10px', background: 'var(--bg-card)', borderRadius: 6, border: '1px solid var(--border)' }
                        },
                          React.createElement('div', { style: { flex: 1, minWidth: 0 } },
                            React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 6, flexWrap: 'wrap' } },
                              React.createElement('span', { style: { fontWeight: 600, fontSize: '0.84rem' } }, prod.name),
                              r.sku && React.createElement('span', { style: { fontSize: '0.72rem', color: 'var(--text-secondary)' } }, `(${r.sku})`),
                              React.createElement('span', { style: { fontSize: '0.68rem', fontWeight: 700, padding: '1px 6px', borderRadius: 4, background: 'rgba(239, 68, 68, 0.1)', color: '#dc2626' } }, urgency)
                            ),
                            React.createElement('div', { style: { fontSize: '0.74rem', color: 'var(--text-secondary)', marginTop: 2 } },
                              `Stock: ${r.currentStock ?? 0} / Min: ${r.minStockLevel ?? '-'} • Incoming PO: ${r.incomingPoQty ?? 0} • Forecast Demand: ${Math.round(Number(r.forecastDemand || 0))} • ${formatReasonLabel(r.recommendationReason)}`
                            )
                          ),
                          React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 6 } },
                            React.createElement('input', {
                              type: 'number',
                              min: 1,
                              className: 'input',
                              style: { width: 64, padding: '4px 6px', fontSize: '0.8rem', textAlign: 'right' },
                              value: displayQty,
                              onChange: e => {
                                const val = Math.max(1, parseInt(e.target.value || '1', 10));
                                setForecastQtyOverrides(prev => ({ ...prev, [pId]: val }));
                              }
                            }),
                            React.createElement('button', {
                              className: 'btn btn-xs btn-primary',
                              onClick: () => handleAddCatalogProduct(prod, displayQty, true)
                            }, '+ Add')
                          )
                        );
                      })
                    )
                ),

                // RECOMMENDED FOR REORDER (Vertical Reflowing List)
                availableRecommendations.length > 0 && React.createElement('div', {
                  style: {
                    background: 'var(--bg-secondary)',
                    border: '1px solid var(--border)',
                    borderRadius: 8,
                    padding: '12px 16px',
                    marginBottom: 18
                  }
                },
                  React.createElement('div', { style: { fontSize: '0.82rem', fontWeight: 700, color: 'var(--text-primary)', marginBottom: 8, display: 'flex', alignItems: 'center', justifyContent: 'space-between' } },
                    React.createElement('span', null, `RECOMMENDED FOR REORDER (${availableRecommendations.length})`),
                    React.createElement('span', { style: { fontSize: '0.74rem', color: 'var(--text-secondary)', fontWeight: 400 } },
                      'Suggestions based on forecast demand and minimum stock'
                    )
                  ),
                  React.createElement('div', {
                    style: {
                      maxHeight: 180,
                      overflowY: 'auto',
                      border: '1px solid var(--border)',
                      borderRadius: 6,
                      background: 'var(--bg-card)'
                    }
                  },
                    React.createElement('table', { style: { width: '100%', margin: 0, fontSize: '0.82rem', borderCollapse: 'collapse' } },
                      React.createElement('thead', { style: { position: 'sticky', top: 0, background: 'var(--bg-secondary)', zIndex: 1, borderBottom: '1px solid var(--border)' } },
                        React.createElement('tr', null,
                          React.createElement('th', { style: { textAlign: 'left', padding: '6px 12px', fontWeight: 600 } }, 'Product'),
                          React.createElement('th', { style: { textAlign: 'right', padding: '6px 12px', fontWeight: 600 } }, 'Current / Min'),
                          React.createElement('th', { style: { textAlign: 'right', padding: '6px 12px', fontWeight: 600 } }, 'Recommended'),
                          React.createElement('th', { style: { textAlign: 'center', padding: '6px 12px', fontWeight: 600 } }, 'Signal Reason'),
                          React.createElement('th', { style: { textAlign: 'center', padding: '6px 12px', width: 80 } }, 'Action')
                        )
                      ),
                      React.createElement('tbody', null,
                        availableRecommendations.map(r => {
                          const finalQty = Math.round(Number(r.recommendedOrderQty || 1));
                          const reasonKey = r.recommendationReason || 'HEALTHY';
                          let reasonBadgeStyle = { background: 'rgba(100, 116, 139, 0.1)', color: 'var(--text-secondary)' };
                          let reasonText = 'Healthy';
                          if (reasonKey === 'BOTH') {
                            reasonBadgeStyle = { background: 'rgba(124, 58, 237, 0.12)', color: '#7c3aed' };
                            reasonText = 'Forecast & Min';
                          } else if (reasonKey === 'FORECAST') {
                            reasonBadgeStyle = { background: 'rgba(79, 70, 229, 0.12)', color: '#4f46e5' };
                            reasonText = 'Forecast';
                          } else if (reasonKey === 'MINIMUM_STOCK') {
                            reasonBadgeStyle = { background: 'rgba(217, 119, 6, 0.12)', color: '#d97706' };
                            reasonText = 'Min Stock';
                          }

                          return React.createElement('tr', {
                            key: r.id || r.productId,
                            style: { borderBottom: '1px solid var(--border)' }
                          },
                            React.createElement('td', { style: { padding: '6px 12px' } },
                              React.createElement('div', { style: { fontWeight: 600, color: 'var(--text-primary)' } }, r.productName),
                              React.createElement('div', { style: { fontSize: '0.72rem', color: 'var(--text-secondary)' } },
                                `${r.hsnCode ? `HSN: ${r.hsnCode} • ` : (r.sku ? `SKU: ${r.sku} • ` : '')}${r.category || 'General'}`
                              )
                            ),
                            React.createElement('td', { style: { textAlign: 'right', padding: '6px 12px', color: 'var(--text-secondary)' } },
                              `${fmtNum(r.currentStock || 0, 0)} / ${fmtNum(r.minStockLevel || 0, 0)}`
                            ),
                            React.createElement('td', { style: { textAlign: 'right', padding: '6px 12px', fontWeight: 700, color: '#4f46e5' } },
                              `Rec: ${finalQty} ${r.unit || 'pcs'}`
                            ),
                            React.createElement('td', { style: { textAlign: 'center', padding: '6px 12px' } },
                              React.createElement('span', {
                                style: {
                                  fontSize: '0.72rem',
                                  fontWeight: 700,
                                  padding: '2px 8px',
                                  borderRadius: 4,
                                  whiteSpace: 'nowrap',
                                  ...reasonBadgeStyle
                                }
                              }, reasonText)
                            ),
                            React.createElement('td', { style: { textAlign: 'center', padding: '6px 12px' } },
                              React.createElement('button', {
                                className: 'btn btn-xs btn-primary',
                                style: { fontWeight: 700, padding: '3px 10px' },
                                onClick: () => handleAddRecommendationToOrder(r)
                              }, '+ Add')
                            )
                          );
                        })
                      )
                    )
                  )
                ),

                // ORDER ITEMS (Invoice-Style Table)
                React.createElement('div', { style: { marginBottom: 12 } },
                  React.createElement('div', { style: { fontSize: '0.88rem', fontWeight: 700, color: 'var(--text-primary)', marginBottom: 8 } },
                    'ORDER ITEMS'
                  ),

                  orderItems.length === 0 ? React.createElement('div', {
                    style: { textAlign: 'center', padding: '40px 20px', border: '1px dashed var(--border)', borderRadius: 8 }
                  },
                    React.createElement('div', { style: { fontSize: '1.8rem', marginBottom: 6 } }, '📋'),
                    React.createElement('div', { style: { fontWeight: 700, fontSize: '1rem' } }, 'No items in order'),
                    React.createElement('div', { style: { fontSize: '0.82rem', color: 'var(--text-secondary)', marginTop: 4 } },
                      'Search for products above, add recommendations, or create a new product to begin.'
                    )
                  ) : React.createElement('div', { className: 'table-container', style: { border: '1px solid var(--border)', borderRadius: 8, overflow: 'hidden' } },
                    React.createElement('table', { style: { width: '100%', margin: 0 } },
                      React.createElement('thead', null, React.createElement('tr', null,
                        React.createElement('th', { style: { width: '28%', padding: '10px 14px' } }, 'Product'),
                        React.createElement('th', { style: { width: '12%', textAlign: 'center' } }, 'Quantity'),
                        React.createElement('th', { style: { width: '14%', textAlign: 'right' } }, 'Unit Cost'),
                        React.createElement('th', { style: { width: '28%' } }, 'Vendor'),
                        React.createElement('th', { style: { width: '12%', textAlign: 'right' } }, 'Total'),
                        React.createElement('th', { style: { width: '6%', textAlign: 'center' } }, '')
                      )),
                      React.createElement('tbody', null,
                        orderItems.map((row, idx) => {
                          const isUnassigned = !row.partyId;
                          const lineTotal = (Number(row.orderQty) || 0) * (Number(row.unitCost) || 0);

                          return React.createElement('tr', {
                            key: row._key,
                            style: { background: isUnassigned ? 'rgba(245, 158, 11, 0.04)' : undefined }
                          },
                            // Product Name & Source
                            React.createElement('td', { style: { padding: '8px 14px' } },
                              React.createElement('div', { style: { fontWeight: 600, fontSize: '0.88rem' } }, row.name),
                              React.createElement('div', { style: { fontSize: '0.72rem', color: 'var(--text-secondary)' } },
                                `${row.hsnCode ? `HSN: ${row.hsnCode} • ` : (row.sku ? `SKU: ${row.sku} • ` : '')}Source: ${formatReasonLabel(row.source)}`
                              )
                            ),

                            // Quantity (Inline Editable with Enter key support)
                            React.createElement('td', { style: { textAlign: 'center' } },
                              React.createElement('input', {
                                id: `input_qty_${idx}`,
                                type: 'number',
                                min: '1',
                                step: 'any',
                                className: 'input input-sm',
                                style: { width: 80, textAlign: 'center', fontWeight: 700 },
                                value: row.orderQty,
                                onKeyDown: e => handleCellKeyDown(e, idx, 'qty'),
                                onChange: e => updateOrderItem(row._key, { orderQty: Math.max(1, parseFloat(e.target.value) || 1) })
                              })
                            ),

                            // Unit Cost (Procurement Cost defaulting to costPrice)
                            React.createElement('td', { style: { textAlign: 'right' } },
                              React.createElement('input', {
                                id: `input_cost_${idx}`,
                                type: 'number',
                                min: '0',
                                step: 'any',
                                className: 'input input-sm',
                                style: { width: 95, textAlign: 'right' },
                                value: row.unitCost,
                                onKeyDown: e => handleCellKeyDown(e, idx, 'cost'),
                                onChange: e => updateOrderItem(row._key, { unitCost: parseFloat(e.target.value) || 0 })
                              })
                            ),

                            // Vendor Selector
                            React.createElement('td', null,
                              React.createElement('div', { style: { display: 'flex', gap: 6, alignItems: 'center' } },
                                React.createElement('select', {
                                  className: 'select select-sm w-full',
                                  style: {
                                    borderColor: isUnassigned ? '#f59e0b' : undefined,
                                    fontWeight: isUnassigned ? 600 : 400
                                  },
                                  value: row.partyId || '',
                                  onChange: e => handleVendorChange(row._key, e.target.value)
                                },
                                  React.createElement('option', { value: '' }, 'Choose Vendor...'),
                                  partiesList.map(v => React.createElement('option', { key: v.id, value: v.id }, v.name))
                                ),
                                React.createElement('button', {
                                  className: 'btn btn-outline btn-xs',
                                  style: { fontWeight: 700, padding: '2px 6px' },
                                  title: 'Add New Vendor',
                                  onClick: () => { setTargetVendorRowKey(row._key); setShowAddVendorModal(true); }
                                }, '+')
                              ),
                              row.provenanceDetail && React.createElement('div', {
                                style: { fontSize: '0.68rem', color: isUnassigned ? '#d97706' : 'var(--text-secondary)', marginTop: 2 }
                              }, row.provenanceDetail)
                            ),

                            // Line Total
                            React.createElement('td', { style: { textAlign: 'right', fontWeight: 600, fontSize: '0.88rem' } },
                              fmtCurrency(lineTotal)
                            ),

                            // Remove Action
                            React.createElement('td', { style: { textAlign: 'center' } },
                              React.createElement('button', {
                                className: 'btn-icon-danger',
                                onClick: () => removeOrderItem(row._key),
                                style: { background: 'none', border: 'none', cursor: 'pointer', opacity: 0.6, fontSize: '0.9rem' },
                                title: 'Remove line'
                              }, '✕')
                            )
                          );
                        })
                      )
                    )
                  )
                ),

                // Inline Vendor Validation Warning (Compact)
                unassignedItems.length > 0 && React.createElement('div', {
                  style: {
                    padding: '8px 12px',
                    background: '#fffbeb',
                    border: '1px solid #fde68a',
                    borderRadius: 6,
                    fontSize: '0.82rem',
                    color: '#b45309',
                    marginBottom: 12,
                    display: 'flex',
                    alignItems: 'center',
                    gap: 6
                  }
                },
                  React.createElement('span', null, 'ℹ️'),
                  React.createElement('span', null,
                    `${unassignedItems.length} product(s) need a vendor before purchase orders can be created.`
                  )
                )
              ) : (
                workspaceStep === 2 ? React.createElement(React.Fragment, null,
                  // STEP 2: REVIEW PURCHASE ORDERS (Grouped by Vendor)
                  React.createElement('div', { style: { display: 'flex', flexWrap: 'wrap', gap: 14, marginBottom: 18 } },
                    React.createElement('div', { style: { flex: 1, minWidth: 200 } },
                      React.createElement('label', { style: { fontSize: '0.78rem', fontWeight: 600, display: 'block', marginBottom: 4 } }, 'Expected Delivery Date'),
                      React.createElement('input', {
                        type: 'date',
                        className: 'input w-full',
                        value: expectedDeliveryDate,
                        onChange: e => setExpectedDeliveryDate(e.target.value)
                      })
                    ),
                    React.createElement('div', { style: { flex: 2, minWidth: 260 } },
                      React.createElement('label', { style: { fontSize: '0.78rem', fontWeight: 600, display: 'block', marginBottom: 4 } }, 'Default Order Notes'),
                      React.createElement('input', {
                        type: 'text',
                        className: 'input w-full',
                        value: orderNotes,
                        onChange: e => setOrderNotes(e.target.value)
                      })
                    ),
                    React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 8, padding: '0 8px', marginTop: 20 } },
                      React.createElement('input', {
                        type: 'checkbox',
                        id: 'chkHidePrices',
                        checked: hidePricesOnPo,
                        onChange: e => setHidePricesOnPo(e.target.checked)
                      }),
                      React.createElement('label', { htmlFor: 'chkHidePrices', style: { fontSize: '0.82rem', cursor: 'pointer' } }, 'Hide Prices on Vendor Document')
                    )
                  ),

                  // Vendor Cards
                  React.createElement('div', { style: { display: 'flex', flexDirection: 'column', gap: 14 } },
                    groupedVendorOrders.map((group, gIdx) => {
                      return React.createElement('div', {
                        key: group.partyId || gIdx,
                        style: {
                          border: '1px solid var(--border)',
                          borderRadius: 8,
                          padding: '14px 18px',
                          background: 'var(--bg-card)'
                        }
                      },
                        React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 10, borderBottom: '1px solid var(--border)', paddingBottom: 8 } },
                          React.createElement('div', null,
                            React.createElement('h4', { style: { margin: 0, fontSize: '0.95rem', fontWeight: 700 } }, group.partyName),
                            React.createElement('div', { style: { fontSize: '0.72rem', color: 'var(--text-secondary)' } },
                              `${group.items.length} item(s) • PO #${gIdx + 1}`
                            )
                          ),
                          React.createElement('div', { style: { textAlign: 'right' } },
                            React.createElement('div', { style: { fontSize: '0.75rem', color: 'var(--text-secondary)' } }, 'Vendor PO Total'),
                            React.createElement('div', { style: { fontSize: '1.05rem', fontWeight: 800, color: '#4f46e5' } },
                              fmtCurrency(group.grandTotal)
                            )
                          )
                        ),
                        React.createElement('table', { style: { width: '100%', fontSize: '0.82rem' } },
                          React.createElement('thead', null, React.createElement('tr', { style: { borderBottom: '1px solid var(--border)' } },
                            React.createElement('th', { style: { textAlign: 'left', padding: '4px 0' } }, 'Item'),
                            React.createElement('th', { style: { textAlign: 'center', width: 80 } }, 'Qty'),
                            React.createElement('th', { style: { textAlign: 'right', width: 100 } }, 'Unit Cost'),
                            React.createElement('th', { style: { textAlign: 'right', width: 110 } }, 'Total')
                          )),
                          React.createElement('tbody', null,
                            group.items.map(it => React.createElement('tr', { key: it._key },
                              React.createElement('td', { style: { padding: '6px 0' } },
                                React.createElement('strong', null, it.name),
                                (it.hsnCode || it.sku) && React.createElement('span', { style: { fontSize: '0.7rem', color: 'var(--text-secondary)', marginLeft: 6 } }, `(${it.hsnCode || it.sku})`)
                              ),
                              React.createElement('td', { style: { textAlign: 'center' } }, `${it.orderQty} ${it.unit}`),
                              React.createElement('td', { style: { textAlign: 'right' } }, fmtCurrency(it.unitCost)),
                              React.createElement('td', { style: { textAlign: 'right', fontWeight: 600 } }, fmtCurrency(it.lineTotal))
                            ))
                          )
                        )
                      );
                    })
                  )
                ) : (
                  // STEP 3: COMPLETION HUB (Supports successes & isolated failures)
                  workspaceStep === 3 ? React.createElement('div', { style: { textAlign: 'center', padding: '24px 20px' } },
                    React.createElement('div', { style: { fontSize: '2.5rem', marginBottom: 8 } },
                      failedPos.length === 0 ? '🎉' : (createdPos.length > 0 ? '⚡' : '⚠️')
                    ),
                    React.createElement('h3', { style: { margin: 0, fontSize: '1.3rem', fontWeight: 800 } },
                      failedPos.length === 0
                        ? `${createdPos.length} Purchase Order(s) Created Successfully`
                        : (createdPos.length > 0
                          ? `${createdPos.length} Purchase Order(s) Created, ${failedPos.length} Failed`
                          : `${failedPos.length} Purchase Order(s) Failed to Generate`)
                    ),
                    React.createElement('p', { style: { margin: '6px 0 20px', color: 'var(--text-secondary)', fontSize: '0.85rem' } },
                      failedPos.length === 0
                        ? 'All purchase orders have been saved in ISSUED status and linked to respective suppliers.'
                        : 'Independent transaction boundaries were preserved. Successful vendor orders are saved; failed vendor orders can be retried.'
                    ),

                    // Partial Failures Alert & Retry Card
                    failedPos && failedPos.length > 0 && React.createElement('div', {
                      style: {
                        maxWidth: 640,
                        margin: '0 auto 20px',
                        textAlign: 'left',
                        background: 'rgba(239, 68, 68, 0.08)',
                        border: '1px solid rgba(239, 68, 68, 0.3)',
                        borderRadius: 8,
                        padding: '12px 16px'
                      }
                    },
                      React.createElement('div', { style: { display: 'flex', alignItems: 'center', justifyContent: 'space-between', marginBottom: 8 } },
                        React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 8 } },
                          React.createElement('span', { style: { fontSize: '1.1rem' } }, '⚠️'),
                          React.createElement('span', { style: { fontWeight: 700, color: 'var(--status-error)', fontSize: '0.88rem' } },
                            `${failedPos.length} Supplier Order(s) Failed`
                          )
                        ),
                        React.createElement('button', {
                          className: 'btn btn-xs btn-primary',
                          disabled: orderExecuting,
                          onClick: handleRetryFailedOrders,
                          style: { fontWeight: 700 }
                        }, orderExecuting ? 'Retrying...' : '🔄 Retry Failed Orders')
                      ),
                      React.createElement('div', { style: { fontSize: '0.75rem', color: 'var(--text-secondary)', marginBottom: 8 } },
                        'Successful vendor orders were isolated and saved. Click "Retry Failed Orders" to resubmit only the failed supplier orders.'
                      ),
                      failedPos.map((f, idx) => React.createElement('div', {
                        key: f.partyId || idx,
                        style: {
                          background: 'var(--bg-card)',
                          border: '1px solid rgba(239, 68, 68, 0.2)',
                          borderRadius: 6,
                          padding: '8px 12px',
                          marginTop: 6,
                          display: 'flex',
                          justifyContent: 'space-between',
                          alignItems: 'center'
                        }
                      },
                        React.createElement('div', null,
                          React.createElement('div', { style: { fontWeight: 600, fontSize: '0.82rem' } }, f.partyName || `Vendor #${f.partyId}`),
                          React.createElement('div', { style: { fontSize: '0.74rem', color: 'var(--status-error)' } }, f.errorMessage || 'Unknown error occurred')
                        ),
                        React.createElement('span', {
                          className: 'badge',
                          style: { background: 'rgba(239, 68, 68, 0.15)', color: 'var(--status-error)', fontSize: '0.68rem', fontWeight: 600 }
                        }, f.retryable !== false ? 'Retryable' : 'Failed')
                      ))
                    ),

                    // Quick Actions for Successful POs
                    createdPos.length > 0 && React.createElement('div', { style: { display: 'flex', justifyContent: 'center', gap: 10, flexWrap: 'wrap', marginBottom: 24 } },
                      React.createElement('button', {
                        className: 'btn btn-primary',
                        style: { fontWeight: 700 },
                        onClick: handlePrintAllPos
                      }, 'Print All Purchase Orders'),
                      React.createElement('button', {
                        className: 'btn btn-outline',
                        style: { fontWeight: 600 },
                        onClick: handleDownloadCombinedPdf
                      }, 'Download Combined PDF'),
                      React.createElement('button', {
                        className: 'btn btn-outline',
                        style: { fontWeight: 600 },
                        onClick: handleDownloadZip
                      }, 'Download ZIP Bundle')
                    ),

                    // PO Summary Cards
                    createdPos.length > 0 && React.createElement('div', { style: { maxWidth: 640, margin: '0 auto', textAlign: 'left', border: '1px solid var(--border)', borderRadius: 8, overflow: 'hidden' } },
                      React.createElement('div', { style: { background: 'var(--bg-secondary)', padding: '10px 16px', fontWeight: 700, fontSize: '0.82rem', borderBottom: '1px solid var(--border)' } },
                        'Generated Purchase Orders'
                      ),
                      createdPos.map(po => React.createElement('div', {
                        key: po.id,
                        style: { padding: '12px 16px', borderBottom: '1px solid var(--border)', display: 'flex', justifyContent: 'space-between', alignItems: 'center' }
                      },
                        React.createElement('div', null,
                          React.createElement('div', { style: { fontWeight: 700, color: '#4f46e5' } }, po.poNumber || `PO #${po.id}`),
                          React.createElement('div', { style: { fontSize: '0.78rem', color: 'var(--text-secondary)' } },
                            `${po.partyName || (po.party ? po.party.name : 'Vendor')} • ${(po.items || []).length} item(s)`
                          )
                        ),
                        React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 10 } },
                          React.createElement('div', { style: { fontWeight: 700 } }, fmtCurrency(po.totalAmount)),
                          React.createElement('button', {
                            className: 'btn btn-xs btn-outline',
                            onClick: () => handleDownloadSinglePoPdf(po)
                          }, 'PDF')
                        )
                      ))
                    )
                  ) : null
                )
              )
            )
          ),

          // Modal Footer
          React.createElement('div', {
            style: {
              padding: '14px 24px',
              borderTop: '1px solid var(--border)',
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'space-between',
              background: 'var(--bg-secondary)'
            }
          },
            workspaceStep === 1 ? React.createElement(React.Fragment, null,
              React.createElement('div', { style: { fontSize: '0.85rem', color: 'var(--text-secondary)' } },
                `${orderItems.length} item(s) • ${groupedVendorOrders.filter(g => g.partyId).length} vendor(s) • Total: ${fmtCurrency(totalOrderAmount)}`
              ),
              React.createElement('div', { style: { display: 'flex', gap: 10 } },
                React.createElement('button', { className: 'btn btn-outline', onClick: () => setShowOrderWorkspace(false) }, 'Cancel'),
                React.createElement('button', {
                  className: 'btn btn-primary',
                  style: { fontWeight: 700 },
                  disabled: orderItems.length === 0 || unassignedItems.length > 0,
                  onClick: handleProceedToReview
                }, 'Review Orders →')
              )
            ) : (
              workspaceStep === 2 ? React.createElement(React.Fragment, null,
                React.createElement('div', { style: { fontSize: '0.9rem', fontWeight: 700, color: '#4f46e5' } },
                  `Grand Total: ${fmtCurrency(totalOrderAmount)}`
                ),
                React.createElement('div', { style: { display: 'flex', gap: 10 } },
                  React.createElement('button', { className: 'btn btn-outline', onClick: () => setWorkspaceStep(1), disabled: orderExecuting }, '← Back to Order Items'),
                  React.createElement('button', {
                    className: 'btn btn-primary',
                    style: { fontWeight: 700 },
                    disabled: orderExecuting,
                    onClick: handleExecuteBatchPo
                  }, orderExecuting ? 'Creating POs...' : `Create ${groupedVendorOrders.filter(g => g.partyId).length} Purchase Orders`)
                )
              ) : (
                React.createElement('div', { style: { display: 'flex', justifyContent: 'flex-end', width: '100%' } },
                  React.createElement('button', {
                    className: 'btn btn-primary',
                    onClick: () => {
                      setShowOrderWorkspace(false);
                      loadRecommendations();
                    }
                  }, 'Done & Return to Queue')
                )
              )
            )
          )
      ),

      // ═══════════════════════════════════════════════════════════════════
      // SUB-MODAL 1: ADD NEW VENDOR (z-index 10200 above PO Workspace)
      // ═══════════════════════════════════════════════════════════════════
      showAddVendorModal && React.createElement('div', {
        className: 'modal-overlay modal-nested',
        style: { zIndex: (typeof window !== 'undefined' && window.RupeeModalStack) ? window.RupeeModalStack.getZIndex('po_add_vendor_modal', 'nested') : 10200 },
        onClick: () => { if (!savingVendor) setShowAddVendorModal(false); }
      },
        React.createElement('div', {
          className: 'modal-content card',
          style: { maxWidth: 440, width: '92%', margin: '60px auto', padding: 22 },
          onClick: e => e.stopPropagation()
        },
          React.createElement('h3', { style: { margin: '0 0 14px 0', fontSize: '1.1rem', fontWeight: 700 } }, 'Add New Vendor'),
          React.createElement('div', { style: { display: 'flex', flexDirection: 'column', gap: 10 } },
            React.createElement('input', {
              className: 'input',
              placeholder: 'Vendor / Supplier Name *',
              value: vendorForm.name,
              onChange: e => setVendorForm(f => ({ ...f, name: e.target.value }))
            }),
            React.createElement('input', {
              className: 'input',
              placeholder: 'Contact Person',
              value: vendorForm.contactPerson,
              onChange: e => setVendorForm(f => ({ ...f, contactPerson: e.target.value }))
            }),
            React.createElement('input', {
              className: 'input',
              placeholder: 'Phone Number',
              value: vendorForm.phone,
              onChange: e => setVendorForm(f => ({ ...f, phone: e.target.value }))
            }),
            React.createElement('input', {
              className: 'input',
              placeholder: 'Email Address',
              value: vendorForm.email,
              onChange: e => setVendorForm(f => ({ ...f, email: e.target.value }))
            }),
            React.createElement('input', {
              className: 'input',
              placeholder: 'GSTIN (Optional)',
              value: vendorForm.gstin,
              onChange: e => setVendorForm(f => ({ ...f, gstin: e.target.value }))
            }),
            React.createElement('textarea', {
              className: 'input',
              rows: 2,
              placeholder: 'Address (Optional)',
              value: vendorForm.address,
              onChange: e => setVendorForm(f => ({ ...f, address: e.target.value }))
            })
          ),
          React.createElement('div', { style: { display: 'flex', justifyContent: 'flex-end', gap: 10, marginTop: 16 } },
            React.createElement('button', { className: 'btn btn-outline', onClick: () => setShowAddVendorModal(false), disabled: savingVendor }, 'Cancel'),
            React.createElement('button', { className: 'btn btn-primary', onClick: handleSaveNewVendor, disabled: savingVendor }, savingVendor ? 'Saving...' : 'Save & Select Vendor')
          )
        )
      ),

      // ═══════════════════════════════════════════════════════════════════
      // SUB-MODAL 2: CREATE NEW PRODUCT (z-index 10200 above PO Workspace)
      // ═══════════════════════════════════════════════════════════════════
      showCreateProductModal && React.createElement('div', {
        className: 'modal-overlay modal-nested',
        style: { zIndex: (typeof window !== 'undefined' && window.RupeeModalStack) ? window.RupeeModalStack.getZIndex('po_create_product_modal', 'nested') : 10200 },
        onClick: () => { if (!savingProduct) setShowCreateProductModal(false); }
      },
        React.createElement('div', {
          className: 'modal-content card',
          style: { maxWidth: 580, width: '94%', maxHeight: '90vh', overflowY: 'auto', margin: '40px auto', padding: 22 },
          onClick: e => e.stopPropagation()
        },
          React.createElement('h3', { style: { margin: '0 0 14px 0', fontSize: '1.15rem', fontWeight: 700 } }, 'Create New Product'),
          React.createElement('div', { style: { display: 'flex', flexDirection: 'column', gap: 12 } },
            // Name
            React.createElement('div', null,
              React.createElement('label', { style: { fontSize: '0.78rem', fontWeight: 600, display: 'block', marginBottom: 4 } }, 'Product Name *'),
              React.createElement('input', {
                className: 'input w-full',
                placeholder: 'e.g. 4K Smart TV',
                value: productForm.name,
                onChange: e => setProductForm(f => ({ ...f, name: e.target.value }))
              })
            ),

            // HSN/SAC & Barcode
            React.createElement('div', { style: { display: 'flex', gap: 10 } },
              React.createElement('div', { style: { flex: 1 } },
                React.createElement('label', { style: { fontSize: '0.78rem', fontWeight: 600, display: 'block', marginBottom: 4 } }, 'HSN / SAC Code'),
                React.createElement('input', {
                  className: 'input w-full',
                  placeholder: 'e.g. 8528 or 9983',
                  value: productForm.hsnCode || '',
                  onChange: e => setProductForm(f => ({ ...f, hsnCode: e.target.value }))
                })
              ),
              React.createElement('div', { style: { flex: 1 } },
                React.createElement('label', { style: { fontSize: '0.78rem', fontWeight: 600, display: 'block', marginBottom: 4 } }, 'Barcode'),
                React.createElement('input', {
                  className: 'input w-full',
                  placeholder: 'e.g. 8901234567890',
                  value: productForm.barcode,
                  onChange: e => setProductForm(f => ({ ...f, barcode: e.target.value }))
                })
              )
            ),

            // Category & Unit
            React.createElement('div', { style: { display: 'flex', gap: 10 } },
              React.createElement('div', { style: { flex: 2 } },
                React.createElement('label', { style: { fontSize: '0.78rem', fontWeight: 600, display: 'block', marginBottom: 4 } }, 'Category *'),
                React.createElement('input', {
                  className: 'input w-full',
                  list: 'categoryOptions',
                  placeholder: 'Select or type category...',
                  value: productForm.category,
                  onChange: e => setProductForm(f => ({ ...f, category: e.target.value }))
                }),
                React.createElement('datalist', { id: 'categoryOptions' },
                  categoryList.map(c => React.createElement('option', { key: c, value: c }))
                )
              ),
              React.createElement('div', { style: { flex: 1 } },
                React.createElement('label', { style: { fontSize: '0.78rem', fontWeight: 600, display: 'block', marginBottom: 4 } }, 'Unit'),
                React.createElement('input', {
                  className: 'input w-full',
                  placeholder: 'pcs, kg, etc.',
                  value: productForm.unit,
                  onChange: e => setProductForm(f => ({ ...f, unit: e.target.value }))
                })
              )
            ),

            // Purchase Cost * & Selling Price
            React.createElement('div', { style: { display: 'flex', gap: 10 } },
              React.createElement('div', { style: { flex: 1 } },
                React.createElement('label', { style: { fontSize: '0.78rem', fontWeight: 600, display: 'block', marginBottom: 4 } }, 'Purchase Cost (₹) *'),
                React.createElement('input', {
                  type: 'number',
                  min: '0',
                  step: 'any',
                  className: 'input w-full',
                  placeholder: 'Procurement cost',
                  value: productForm.costPrice,
                  onChange: e => setProductForm(f => ({ ...f, costPrice: e.target.value }))
                })
              ),
              React.createElement('div', { style: { flex: 1 } },
                React.createElement('label', { style: { fontSize: '0.78rem', fontWeight: 600, display: 'block', marginBottom: 4 } }, 'Selling Price (₹)'),
                React.createElement('input', {
                  type: 'number',
                  min: '0',
                  step: 'any',
                  className: 'input w-full',
                  placeholder: 'Retail price',
                  value: productForm.price,
                  onChange: e => setProductForm(f => ({ ...f, price: e.target.value }))
                })
              )
            ),

            // Minimum Stock & GST %
            React.createElement('div', { style: { display: 'flex', gap: 10 } },
              React.createElement('div', { style: { flex: 1 } },
                React.createElement('label', { style: { fontSize: '0.78rem', fontWeight: 600, display: 'block', marginBottom: 4 } }, 'Minimum Stock'),
                React.createElement('input', {
                  type: 'number',
                  min: '0',
                  className: 'input w-full',
                  placeholder: 'e.g. 5',
                  value: productForm.minStockLevel,
                  onChange: e => setProductForm(f => ({ ...f, minStockLevel: e.target.value }))
                })
              ),
              React.createElement('div', { style: { flex: 1 } },
                React.createElement('label', { style: { fontSize: '0.78rem', fontWeight: 600, display: 'block', marginBottom: 4 } }, 'GST %'),
                React.createElement('select', {
                  className: 'select w-full',
                  value: productForm.gstPercentage,
                  onChange: e => setProductForm(f => ({ ...f, gstPercentage: e.target.value }))
                },
                  ['0', '5', '12', '18', '28'].map(g => React.createElement('option', { key: g, value: g }, `${g}%`))
                )
              ),
              React.createElement('div', { style: { flex: 1 } },
                React.createElement('label', { style: { fontSize: '0.78rem', fontWeight: 600, display: 'block', marginBottom: 4 } }, 'HSN Code'),
                React.createElement('input', {
                  className: 'input w-full',
                  placeholder: 'HSN code',
                  value: productForm.hsnCode,
                  onChange: e => setProductForm(f => ({ ...f, hsnCode: e.target.value }))
                })
              )
            ),

            // Preferred Vendor
            React.createElement('div', null,
              React.createElement('label', { style: { fontSize: '0.78rem', fontWeight: 600, display: 'block', marginBottom: 4 } }, 'Preferred Vendor'),
              React.createElement('select', {
                className: 'select w-full',
                value: productForm.preferredPartyId,
                onChange: e => setProductForm(f => ({ ...f, preferredPartyId: e.target.value }))
              },
                React.createElement('option', { value: '' }, 'None (Select Vendor)'),
                partiesList.map(v => React.createElement('option', { key: v.id, value: v.id }, v.name))
              )
            ),

            // Description
            React.createElement('div', null,
              React.createElement('label', { style: { fontSize: '0.78rem', fontWeight: 600, display: 'block', marginBottom: 4 } }, 'Description (Optional)'),
              React.createElement('textarea', {
                className: 'input w-full',
                rows: 2,
                placeholder: 'Product specifications / notes',
                value: productForm.description,
                onChange: e => setProductForm(f => ({ ...f, description: e.target.value }))
              })
            )
          ),

          React.createElement('div', { style: { display: 'flex', justifyContent: 'flex-end', gap: 10, marginTop: 18 } },
            React.createElement('button', { className: 'btn btn-outline', onClick: () => setShowCreateProductModal(false), disabled: savingProduct }, 'Cancel'),
            React.createElement('button', { className: 'btn btn-primary', onClick: handleSaveNewProduct, disabled: savingProduct }, savingProduct ? 'Saving Product...' : 'Save & Add to Order')
          )
        )
      ),

      // Product Insights Detail Drawer
      detailProductId && React.createElement(ProductDetailDrawer, {
        productId: detailProductId,
        onClose: () => setDetailProductId(null),
        onUseRecommendation: (pId, qty) => {
          setDetailProductId(null);
          const foundRec = recommendations.find(r => (r.productId || r.id) === pId);
          if (foundRec) {
            handleOpenOrderWorkspace({ ...foundRec, recommendedOrderQty: qty });
          }
        }
      })
    );
  }

  // ═══════════════════════════════════════════════════════════════════
  // 5. BULK PRODUCT ADD MODAL (Spreadsheet Batch Input)
  // ═══════════════════════════════════════════════════════════════════
  // ═══════════════════════════════════════════════════════════════════
  // 5. BULK PRODUCT ADD MODAL (Spreadsheet Batch Input)
  // ═══════════════════════════════════════════════════════════════════
  function BulkProductAddModal({ onClose, onSuccess, existingCategories = [] }) {
    const modalContainerRef = React.useRef(null);
    const fileInputRef = React.useRef(null);

    const createEmptyRow = () => ({
      _id: Math.random().toString(36).substr(2, 9),
      name: '',
      hsnCode: '',
      sku: '',
      barcode: '',
      category: '',
      itemType: 'GOODS',
      price: '',
      costPrice: '',
      gstPercentage: '0',
      initialStock: '0',
      minStockLevel: '5',
      unit: 'pcs',
      description: ''
    });

    const [rows, setRows] = useState([createEmptyRow(), createEmptyRow(), createEmptyRow()]);
    const [saving, setSaving] = useState(false);
    const [importingFile, setImportingFile] = useState(false);
    const [previewData, setPreviewData] = useState(null);
    const [selectedImportFile, setSelectedImportFile] = useState(null);
    const [executingImport, setExecutingImport] = useState(false);
    const [errorMsg, setErrorMsg] = useState(null);
    const [showPasteBox, setShowPasteBox] = useState(false);
    const [pasteText, setPasteText] = useState('');
    const [showAdvanced, setShowAdvanced] = useState(false);

    const bulkAddColumns = useMemo(() => [
      { key: 'name', label: 'Product Name', required: true, minWidth: 200, placeholder: 'e.g. Basmati Rice 5kg' },
      { key: 'category', label: 'Category', datalistId: 'bulk-cat-list', width: 140, placeholder: 'Category' },
      { key: 'unit', label: 'Unit', width: 75, placeholder: 'pcs' },
      { key: 'price', label: 'Selling Price (₹)', type: 'number', width: 110, align: 'right', required: true, placeholder: '0.00' },
      { key: 'costPrice', label: 'Cost Price (₹)', type: 'number', width: 110, align: 'right', placeholder: '0.00' },
      { key: 'initialStock', label: 'Opening Stock', type: 'number', width: 100, align: 'right', placeholder: '0' },
      { key: 'minStockLevel', label: 'Min Stock', type: 'number', width: 90, align: 'right', placeholder: '5' },
      { key: 'hsnCode', label: 'HSN/SAC', width: 110, placeholder: 'HSN/SAC' },
      { key: 'itemType', label: 'Type', type: 'select', width: 95, options: [{ value: 'GOODS', label: 'Goods' }, { value: 'SERVICE', label: 'Service' }] },
      { key: 'description', label: 'Description', width: 140, placeholder: 'Notes' },
      // Advanced columns (hidden by default unless showAdvanced = true)
      { key: 'sku', label: 'SKU Code', isAdvanced: true, width: 110, placeholder: 'Optional SKU' },
      { key: 'barcode', label: 'Barcode', isAdvanced: true, width: 120, placeholder: 'Optional Barcode' },
      { key: 'gstPercentage', label: 'GST %', type: 'number', isAdvanced: true, width: 85, align: 'right', placeholder: '0' }
    ], []);

    const focusCell = (rowIdx, colIdx) => {
      const container = modalContainerRef.current;
      if (!container) return;
      const tableRows = container.querySelectorAll('.bulk-product-table tbody tr');
      const targetRow = tableRows[rowIdx];
      if (!targetRow) return;
      const controls = targetRow.querySelectorAll('input:not([type="hidden"]), select');
      let target = controls[colIdx];
      if (target && target.disabled) {
        for (let c = colIdx + 1; c < controls.length; c++) {
          if (!controls[c].disabled) {
            target = controls[c];
            break;
          }
        }
      }
      if (target) {
        target.focus();
        if (target.select) target.select();
      }
    };

    // Auto-focus first input on mount
    useEffect(() => {
      const timer = setTimeout(() => {
        focusCell(0, 0);
      }, 60);
      return () => clearTimeout(timer);
    }, []);

    const updateRow = (index, field, value) => {
      setRows(prev => {
        const next = [...prev];
        next[index] = { ...next[index], [field]: value };
        return next;
      });
    };

    const addRows = (count = 1) => {
      const newRows = [];
      for (let i = 0; i < count; i++) newRows.push(createEmptyRow());
      setRows(prev => [...prev, ...newRows]);
    };

    const removeRow = (index) => {
      if (rows.length <= 1) {
        setRows([createEmptyRow()]);
        return;
      }
      setRows(prev => prev.filter((_, idx) => idx !== index));
    };

    const handleCellKeyDown = (e, rowIdx, colIdx) => {
      if ((e.ctrlKey || e.metaKey) && e.key === 'Enter') {
        e.preventDefault();
        handleSaveBatch();
        return;
      }

      if (e.key === 'Escape') {
        e.preventDefault();
        onClose();
        return;
      }

      const totalRows = rows.length;
      const row = rows[rowIdx];
      const isService = row && row.itemType === 'SERVICE';
      const lastColIdx = 10; // 10 is Unit

      if (e.key === 'Enter') {
        e.preventDefault();
        let nextCol = colIdx + 1;
        if (isService && (nextCol === 8 || nextCol === 9)) {
          nextCol = 10;
        }
        if (nextCol <= lastColIdx) {
          focusCell(rowIdx, nextCol);
        } else {
          if (rowIdx < totalRows - 1) {
            focusCell(rowIdx + 1, 0);
          } else {
            addRows(1);
            setTimeout(() => {
              focusCell(rowIdx + 1, 0);
            }, 50);
          }
        }
      } else if (e.key === 'ArrowDown') {
        if (rowIdx < totalRows - 1) {
          e.preventDefault();
          focusCell(rowIdx + 1, colIdx);
        } else {
          e.preventDefault();
          addRows(1);
          setTimeout(() => {
            focusCell(rowIdx + 1, colIdx);
          }, 50);
        }
      } else if (e.key === 'ArrowUp') {
        if (rowIdx > 0) {
          e.preventDefault();
          focusCell(rowIdx - 1, colIdx);
        }
      } else if (e.key === 'ArrowRight') {
        const isInput = e.target.tagName === 'INPUT';
        const atEnd = !isInput || (e.target.selectionStart === e.target.value.length);
        if (atEnd) {
          let nextCol = colIdx + 1;
          if (isService && (nextCol === 8 || nextCol === 9)) nextCol = 10;
          if (nextCol <= lastColIdx) {
            e.preventDefault();
            focusCell(rowIdx, nextCol);
          } else if (rowIdx < totalRows - 1) {
            e.preventDefault();
            focusCell(rowIdx + 1, 0);
          }
        }
      } else if (e.key === 'ArrowLeft') {
        const isInput = e.target.tagName === 'INPUT';
        const atStart = !isInput || (e.target.selectionStart === 0);
        if (atStart) {
          let prevCol = colIdx - 1;
          if (isService && (prevCol === 9 || prevCol === 8)) prevCol = 7;
          if (prevCol >= 0) {
            e.preventDefault();
            focusCell(rowIdx, prevCol);
          } else if (rowIdx > 0) {
            e.preventDefault();
            focusCell(rowIdx - 1, lastColIdx);
          }
        }
      }
    };

    const parseClipboardLines = (rawText) => {
      const rows = [];
      if (!rawText || !rawText.trim()) return rows;
      const isTab = rawText.includes('\t');
      if (isTab) {
        const lines = rawText.split(/\r?\n/);
        for (let line of lines) {
          if (!line.trim()) continue;
          rows.push(line.split('\t').map(c => c.trim().replace(/^["']|["']$/g, '')));
        }
        return rows;
      }
      let curLine = [];
      let curVal = '';
      let inQuotes = false;
      const chars = rawText.split('');
      for (let i = 0; i < chars.length; i++) {
        const c = chars[i];
        if (inQuotes) {
          if (c === '"') {
            if (i + 1 < chars.length && chars[i + 1] === '"') {
              curVal += '"';
              i++;
            } else {
              inQuotes = false;
            }
          } else {
            curVal += c;
          }
        } else {
          if (c === '"') {
            inQuotes = true;
          } else if (c === ',') {
            curLine.push(curVal.trim());
            curVal = '';
          } else if (c === '\r') {
            if (i + 1 < chars.length && chars[i + 1] === '\n') i++;
            curLine.push(curVal.trim());
            curVal = '';
            if (curLine.length > 0 && curLine.some(x => x)) rows.push(curLine);
            curLine = [];
          } else if (c === '\n') {
            curLine.push(curVal.trim());
            curVal = '';
            if (curLine.length > 0 && curLine.some(x => x)) rows.push(curLine);
            curLine = [];
          } else {
            curVal += c;
          }
        }
      }
      if (curVal.length > 0 || curLine.length > 0) {
        curLine.push(curVal.trim());
        if (curLine.length > 0 && curLine.some(x => x)) rows.push(curLine);
      }
      return rows;
    };

    const handlePasteProcess = () => {
      if (!pasteText || !pasteText.trim()) {
        setShowPasteBox(false);
        return;
      }
      const parsedLines = parseClipboardLines(pasteText.trim());
      if (parsedLines.length === 0) return;

      const firstRow = parsedLines[0];
      const normHeaders = firstRow.map(h => (h || '').toLowerCase().replace(/[^a-z0-9]/g, ''));
      const isHeader = normHeaders.some(n =>
        n === 'name' || n === 'productname' || n === 'itemname' || n === 'product' || n === 'item' ||
        n === 'hsnsaccode' || n === 'hsnsac' || n === 'hsncode' || n === 'saccode' || n === 'hsn' || n === 'sac' || n === 'hsnsaccodes' || n === 'hsntaxcode' ||
        n === 'sku' || n === 'skucode' || n === 'itemcode' || n === 'price' || n === 'sellingprice' || n === 'rate'
      );

      let colMap = { name: 0, hsn: 1, barcode: 2, category: 3, price: 4, costPrice: 5, gst: 6, stock: 7, minStock: 8, unit: 9, itemType: 10, desc: 11 };
      let legacySkuDetected = false;
      let startIdx = 0;
      if (isHeader) {
        startIdx = 1;
        colMap = {};
        normHeaders.forEach((norm, idx) => {
          if (norm === 'name' || norm === 'productname' || norm === 'itemname' || norm === 'product' || norm === 'item' || norm === 'title') {
            if (colMap.name === undefined) colMap.name = idx;
          } else if (norm === 'hsnsaccode' || norm === 'hsnsac' || norm === 'hsncode' || norm === 'saccode' || norm === 'hsn' || norm === 'sac' || norm === 'hsnsaccodes' || norm === 'hsntaxcode') {
            if (colMap.hsn === undefined) colMap.hsn = idx;
          } else if (norm === 'sku' || norm === 'skucode' || norm === 'itemcode') {
            if (colMap.sku === undefined) colMap.sku = idx;
          } else if (norm === 'barcode' || norm === 'barcodenumber' || norm === 'upc' || norm === 'ean') {
            if (colMap.barcode === undefined) colMap.barcode = idx;
          } else if (norm === 'category' || norm === 'group' || norm === 'productcategory') {
            if (colMap.category === undefined) colMap.category = idx;
          } else if (norm === 'cost' || norm === 'costprice' || norm === 'purchaseprice' || norm === 'buyprice') {
            if (colMap.costPrice === undefined) colMap.costPrice = idx;
          } else if (norm === 'price' || norm === 'sellingprice' || norm === 'rate' || norm === 'baseprice' || norm === 'unitprice') {
            if (colMap.price === undefined) colMap.price = idx;
          } else if (norm === 'gst' || norm === 'gstpercent' || norm === 'gstpercentage' || norm === 'tax' || norm === 'taxrate') {
            if (colMap.gst === undefined) colMap.gst = idx;
          } else if (norm === 'min' || norm === 'minstock' || norm === 'minstocklevel' || norm === 'minimumstock' || norm === 'alertstock') {
            if (colMap.minStock === undefined) colMap.minStock = idx;
          } else if (norm === 'stock' || norm === 'initialstock' || norm === 'openingstock' || norm === 'stockquantity' || norm === 'qty' || norm === 'quantity') {
            if (colMap.stock === undefined) colMap.stock = idx;
          } else if (norm === 'unit' || norm === 'uom' || norm === 'unitofmeasure') {
            if (colMap.unit === undefined) colMap.unit = idx;
          } else if (norm === 'itemtype' || norm === 'type') {
            if (colMap.itemType === undefined) colMap.itemType = idx;
          } else if (norm === 'desc' || norm === 'description' || norm === 'notes') {
            if (colMap.desc === undefined) colMap.desc = idx;
          }
        });
        if (colMap.sku !== undefined && colMap.hsn === undefined) {
          legacySkuDetected = true;
        }
      }

      const parsedRows = [];
      for (let i = startIdx; i < parsedLines.length; i++) {
        const parts = parsedLines[i];
        if (!parts || parts.length === 0) continue;
        const name = (colMap.name !== undefined ? parts[colMap.name] : parts[0]) || '';
        if (!name.trim()) continue;

        let hsnVal = '';
        if (colMap.hsn !== undefined && parts[colMap.hsn] !== undefined) {
          hsnVal = String(parts[colMap.hsn]).trim();
        } else if (!isHeader && parts[1] !== undefined) {
          hsnVal = String(parts[1]).trim();
        }

        let skuVal = '';
        if (colMap.sku !== undefined && parts[colMap.sku] !== undefined) {
          skuVal = String(parts[colMap.sku]).trim();
        }

        parsedRows.push({
          _id: Math.random().toString(36).substr(2, 9),
          name: name.trim(),
          hsnCode: hsnVal,
          sku: skuVal,
          barcode: colMap.barcode !== undefined ? (parts[colMap.barcode] || '').trim() : (!isHeader && parts[2] !== undefined ? (parts[2] || '').trim() : ''),
          category: colMap.category !== undefined ? (parts[colMap.category] || '').trim() : (!isHeader && parts[3] !== undefined ? (parts[3] || '').trim() : ''),
          price: colMap.price !== undefined ? (parts[colMap.price] || '').trim() : (!isHeader && parts[4] !== undefined ? (parts[4] || '').trim() : ''),
          costPrice: colMap.costPrice !== undefined ? (parts[colMap.costPrice] || '').trim() : (!isHeader && parts[5] !== undefined ? (parts[5] || '').trim() : ''),
          gstPercentage: colMap.gst !== undefined ? (parts[colMap.gst] || '0').trim() : (!isHeader && parts[6] !== undefined ? (parts[6] || '0').trim() : '0'),
          initialStock: colMap.stock !== undefined ? (parts[colMap.stock] || '0').trim() : (!isHeader && parts[7] !== undefined ? (parts[7] || '0').trim() : '0'),
          minStockLevel: colMap.minStock !== undefined ? (parts[colMap.minStock] || '5').trim() : (!isHeader && parts[8] !== undefined ? (parts[8] || '5').trim() : '5'),
          unit: colMap.unit !== undefined ? (parts[colMap.unit] || 'pcs').trim() : (!isHeader && parts[9] !== undefined ? (parts[9] || 'pcs').trim() : 'pcs'),
          itemType: (colMap.itemType !== undefined ? (parts[colMap.itemType] || 'GOODS') : (!isHeader && parts[10] !== undefined ? (parts[10] || 'GOODS') : 'GOODS')).trim().toUpperCase() === 'SERVICE' ? 'SERVICE' : 'GOODS',
          description: colMap.desc !== undefined ? (parts[colMap.desc] || '').trim() : (!isHeader && parts[11] !== undefined ? (parts[11] || '').trim() : '')
        });
      }

      if (parsedRows.length > 0) {
        setRows(prev => {
          const nonEmpty = prev.filter(r => r.name && r.name.trim());
          return [...nonEmpty, ...parsedRows];
        });
        if (typeof showToast === 'function') {
          showToast(`Imported ${parsedRows.length} rows from clipboard data`, 'success');
        }
      }
      if (legacySkuDetected && typeof showToast === 'function') {
        showToast('Preserved legacy SKU column values without automatic assignment as HSN/SAC code.', 'info');
      }
      setPasteText('');
      setShowPasteBox(false);
    };

    const handleFileChange = async (e) => {
      const file = e.target.files && e.target.files[0];
      if (!file) return;
      setSelectedImportFile(file);
      setImportingFile(true);
      setErrorMsg(null);
      setPreviewData(null);
      try {
        const preview = await API.products.previewFile(file);
        setPreviewData(preview);
        if (typeof showToast === 'function') {
          if (preview.failedCount === 0) {
            showToast(`Preview: ${preview.importedCount} valid rows ready to import!`, 'success');
          } else {
            showToast(`Preview: ${preview.failedCount} row(s) have errors`, 'warning');
          }
        }
      } catch (err) {
        console.error('File preview error:', err);
        setErrorMsg('Import Validation Failed: ' + (err.message || 'Check file format and try again.'));
      } finally {
        setImportingFile(false);
        if (fileInputRef.current) fileInputRef.current.value = '';
      }
    };

    const handleConfirmImport = async () => {
      if (!selectedImportFile) return;
      setExecutingImport(true);
      setErrorMsg(null);
      try {
        const res = await API.products.importFile(selectedImportFile);
        if (typeof showToast === 'function') {
          showToast(`Bulk Import Success: ${res.importedCount || 0} products persisted to inventory!`, 'success');
        }
        if (onSuccess) onSuccess(res.products || []);
        onClose();
      } catch (err) {
        console.error('Import execution error:', err);
        setErrorMsg('Import Execution Failed: ' + (err.message || 'Failed to persist imported records.'));
      } finally {
        setExecutingImport(false);
      }
    };

    const handleLoadPreviewIntoGrid = () => {
      if (!previewData || !previewData.products || previewData.products.length === 0) return;
      const loadedRows = previewData.products.map(p => ({
        _id: Math.random().toString(36).substr(2, 9),
        name: p.name || '',
        hsnCode: p.hsnCode || '',
        sku: p.sku || '',
        barcode: p.barcode || '',
        category: p.category || '',
        itemType: p.itemType || 'GOODS',
        price: p.price != null ? String(p.price) : '',
        costPrice: p.costPrice != null ? String(p.costPrice) : '',
        gstPercentage: p.gstPercentage != null ? String(p.gstPercentage) : '0',
        initialStock: p.stockQuantity != null ? String(p.stockQuantity) : '0',
        minStockLevel: p.minStockLevel != null ? String(p.minStockLevel) : '5',
        unit: p.unit || 'pcs',
        description: p.description || ''
      }));
      setRows(loadedRows);
      setPreviewData(null);
      if (typeof showToast === 'function') {
        showToast(`Loaded ${loadedRows.length} rows into spreadsheet editor`, 'info');
      }
    };

    const handleSaveBatch = async () => {
      setErrorMsg(null);
      const validRows = rows.filter(r => r.name && r.name.trim());
      if (validRows.length === 0) {
        setErrorMsg('Please enter at least one product with a name.');
        return;
      }

      // Check for negative numbers or client-side anomalies
      for (let i = 0; i < validRows.length; i++) {
        const r = validRows[i];
        if (r.price !== '' && Number(r.price) < 0) {
          setErrorMsg(`Row ${i + 1} (${r.name}): Selling price cannot be negative.`);
          return;
        }
        if (r.costPrice !== '' && Number(r.costPrice) < 0) {
          setErrorMsg(`Row ${i + 1} (${r.name}): Cost price cannot be negative.`);
          return;
        }
        if (r.initialStock !== '' && Number(r.initialStock) < 0) {
          setErrorMsg(`Row ${i + 1} (${r.name}): Initial stock cannot be negative.`);
          return;
        }
      }

      const payload = validRows.map(r => {
        const item = {
          name: r.name.trim(),
          hsnCode: r.hsnCode ? r.hsnCode.trim() : null,
          category: r.category ? r.category.trim() : null,
          itemType: r.itemType || 'GOODS',
          price: r.price !== '' && !isNaN(Number(r.price)) ? Number(r.price) : 0,
          costPrice: r.costPrice !== '' && !isNaN(Number(r.costPrice)) ? Number(r.costPrice) : null,
          gstPercentage: r.gstPercentage !== '' && !isNaN(Number(r.gstPercentage)) ? Number(r.gstPercentage) : 0,
          initialStock: r.initialStock !== '' && !isNaN(Number(r.initialStock)) ? Number(r.initialStock) : 0,
          minStockLevel: r.minStockLevel !== '' && !isNaN(Number(r.minStockLevel)) ? Number(r.minStockLevel) : 5,
          unit: r.unit ? r.unit.trim() : 'pcs',
          description: r.description ? r.description.trim() : null,
          inInventory: true
        };
        if (r.sku && r.sku.trim()) item.sku = r.sku.trim();
        if (r.barcode && r.barcode.trim()) item.barcode = r.barcode.trim();
        return item;
      });

      setSaving(true);
      try {
        const saved = await API.products.createBulk(payload);
        if (typeof showToast === 'function') {
          showToast(`Successfully created ${saved.length} products in bulk!`, 'success');
        }
        if (onSuccess) onSuccess(saved);
        onClose();
      } catch (err) {
        console.error('Bulk product add error:', err);
        setErrorMsg(err.message || 'Failed to save products batch. Atomic rollback applied.');
      } finally {
        setSaving(false);
      }
    };

    return React.createElement('div', {
      className: 'modal-backdrop',
      ref: modalContainerRef,
      style: {
        position: 'fixed', top: 0, left: 0, right: 0, bottom: 0,
        background: 'rgba(15, 23, 42, 0.65)', backdropFilter: 'blur(4px)',
        display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 1100, padding: 16
      },
      onClick: (e) => { if (e.target === e.currentTarget) onClose(); }
    },
      React.createElement('div', {
        className: 'card',
        style: {
          width: '95vw', maxWidth: 1250, maxHeight: '92vh',
          display: 'flex', flexDirection: 'column', padding: 0,
          background: 'var(--bg-card)', borderRadius: 14, overflow: 'hidden', boxShadow: '0 20px 25px -5px rgba(0, 0, 0, 0.3)'
        }
      },
        // Modal Header
        React.createElement('div', {
          style: {
            padding: '16px 24px', borderBottom: '1px solid var(--border)',
            display: 'flex', alignItems: 'center', justifyContent: 'space-between', background: 'var(--bg-card-header)'
          }
        },
          React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 10 } },
            React.createElement('span', { style: { fontSize: '1.4rem' } }, '📦'),
            React.createElement('div', null,
              React.createElement('h3', { style: { margin: 0, fontSize: '1.15rem', fontWeight: 700 } }, 'Bulk Product Add (Batch Mode)'),
              React.createElement('div', { style: { fontSize: '0.78rem', color: 'var(--text-secondary)', marginTop: 2 } },
                'Fast keyboard entry: Enter moves between cells, auto-creates rows on last cell. Press Ctrl+Enter to save.'
              )
            )
          ),
          React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 8 } },
            React.createElement('input', {
              type: 'file',
              ref: fileInputRef,
              accept: '.csv, .xlsx, application/vnd.openxmlformats-officedocument.spreadsheetml.sheet, text/csv',
              style: { display: 'none' },
              onChange: handleFileChange
            }),
            React.createElement('button', {
              className: 'btn btn-outline btn-sm',
              onClick: async () => {
                try {
                  const blob = await API.products.downloadTemplateXlsx();
                  const url = URL.createObjectURL(blob);
                  const a = document.createElement('a');
                  a.href = url;
                  a.download = 'products_template.xlsx';
                  document.body.appendChild(a);
                  a.click();
                  document.body.removeChild(a);
                  URL.revokeObjectURL(url);
                } catch (err) {
                  if (typeof showToast === 'function') showToast('Failed to download Excel template: ' + err.message, 'error');
                }
              },
              style: { display: 'flex', alignItems: 'center', gap: 4 }
            }, '📥 Excel (.xlsx) Template'),
            React.createElement('button', {
              className: 'btn btn-outline btn-sm',
              onClick: async () => {
                try {
                  const tpl = await API.products.downloadTemplateCsv();
                  const blob = new Blob([tpl], { type: 'text/csv;charset=utf-8;' });
                  const url = URL.createObjectURL(blob);
                  const a = document.createElement('a');
                  a.href = url;
                  a.download = 'products_template.csv';
                  document.body.appendChild(a);
                  a.click();
                  document.body.removeChild(a);
                  URL.revokeObjectURL(url);
                } catch (err) {
                  if (typeof showToast === 'function') showToast('Failed to download template: ' + err.message, 'error');
                }
              },
              style: { display: 'flex', alignItems: 'center', gap: 4 }
            }, '📥 CSV Template'),
            React.createElement('button', {
              className: 'btn btn-outline btn-sm',
              disabled: importingFile || executingImport,
              onClick: () => fileInputRef.current && fileInputRef.current.click(),
              style: { display: 'flex', alignItems: 'center', gap: 4 }
            }, importingFile ? '⏳ Validating...' : '📁 Upload File (Excel / CSV)'),
            React.createElement('button', {
              className: 'btn btn-outline btn-sm',
              onClick: () => setShowPasteBox(!showPasteBox),
              style: { display: 'flex', alignItems: 'center', gap: 6 }
            }, '📋 Paste Rows'),
            React.createElement('button', {
              className: 'btn btn-ghost btn-sm',
              onClick: onClose,
              style: { fontSize: '1.2rem', padding: '4px 10px' }
            }, '✕')
          )
        ),

        // Pre-Flight Import Preview Section
        previewData && React.createElement('div', {
          style: {
            background: 'var(--bg-secondary)', padding: '16px 20px', borderBottom: '1px solid var(--border)',
            display: 'flex', flexDirection: 'column', gap: 12
          }
        },
          React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 10 } },
            React.createElement('div', null,
              React.createElement('div', { style: { fontWeight: 700, fontSize: '1rem', color: 'var(--text-primary)', display: 'flex', alignItems: 'center', gap: 8 } },
                '📋 Import Preview & Pre-Flight Validation',
                React.createElement('span', { style: { fontSize: '0.8rem', color: 'var(--text-secondary)', fontWeight: 500 } },
                  `(${selectedImportFile ? selectedImportFile.name : 'File'})`
                )
              ),
              React.createElement('div', { style: { display: 'flex', gap: 10, marginTop: 6, fontSize: '0.82rem', flexWrap: 'wrap' } },
                React.createElement('span', { style: { background: 'var(--bg-card)', padding: '2px 8px', borderRadius: 4, border: '1px solid var(--border)' } }, `Total Rows: ${previewData.totalRows}`),
                React.createElement('span', { style: { background: 'rgba(16, 185, 129, 0.1)', color: '#059669', padding: '2px 8px', borderRadius: 4, fontWeight: 600 } }, `✓ Valid to Import: ${previewData.importedCount}`),
                previewData.skippedCount > 0 && React.createElement('span', { style: { background: 'var(--bg-card)', color: 'var(--text-muted)', padding: '2px 8px', borderRadius: 4 } }, `Skipped Blank: ${previewData.skippedCount}`),
                previewData.failedCount > 0 && React.createElement('span', { style: { background: 'rgba(239, 68, 68, 0.1)', color: '#dc2626', padding: '2px 8px', borderRadius: 4, fontWeight: 700 } }, `✕ Errors: ${previewData.failedCount}`)
              )
            ),
            React.createElement('div', { style: { display: 'flex', gap: 8, alignItems: 'center' } },
              previewData.failedCount === 0 && React.createElement('button', {
                className: 'btn btn-primary btn-sm',
                disabled: executingImport,
                onClick: handleConfirmImport,
                style: { fontWeight: 600 }
              }, executingImport ? '⏳ Persisting Records...' : `✓ Confirm & Import ${previewData.importedCount} Products`),
              React.createElement('button', {
                className: 'btn btn-outline btn-sm',
                onClick: handleLoadPreviewIntoGrid
              }, '✏️ Edit Rows in Spreadsheet'),
              React.createElement('button', {
                className: 'btn btn-ghost btn-sm',
                onClick: () => { setPreviewData(null); setSelectedImportFile(null); }
              }, 'Cancel')
            )
          ),
          previewData.errors && previewData.errors.length > 0 && React.createElement('div', {
            style: {
              background: 'rgba(239, 68, 68, 0.08)', border: '1px solid rgba(239, 68, 68, 0.25)', borderRadius: 6,
              padding: 12, maxHeight: 180, overflowY: 'auto'
            }
          },
            React.createElement('div', { style: { fontWeight: 700, fontSize: '0.8rem', color: '#dc2626', marginBottom: 6 } },
              `⚠️ The file has ${previewData.errors.length} validation issue(s). Resolve them or click "Edit Rows in Spreadsheet" to fix:`
            ),
            React.createElement('ul', { style: { margin: 0, paddingLeft: 18, fontSize: '0.78rem', color: '#b91c1c' } },
              previewData.errors.map((err, i) => React.createElement('li', { key: i, style: { marginBottom: 3 } }, err))
            )
          ),
          previewData.warnings && previewData.warnings.length > 0 && React.createElement('div', {
            style: {
              background: 'rgba(245, 158, 11, 0.08)', border: '1px solid rgba(245, 158, 11, 0.25)', borderRadius: 6,
              padding: 10, fontSize: '0.78rem', color: '#b45309'
            }
          },
            previewData.warnings.map((warn, i) => React.createElement('div', { key: i }, `ℹ️ ${warn}`))
          )
        ),

        // Paste box modal section
        showPasteBox && React.createElement('div', {
          style: {
            background: 'var(--bg-secondary)', padding: 16, borderBottom: '1px solid var(--border)',
            display: 'flex', flexDirection: 'column', gap: 10
          }
        },
          React.createElement('div', { style: { fontSize: '0.8rem', fontWeight: 600, color: 'var(--text-primary)' } },
            'Paste tab-separated (from Excel/Sheets) or comma-separated rows with columns: Name, HSN/SAC Code, Barcode, Category, Price, CostPrice, GST%, InitialStock, MinStock, Unit, ItemType'
          ),
          React.createElement('textarea', {
            className: 'form-control',
            rows: 4,
            placeholder: 'Paste rows here...',
            value: pasteText,
            onChange: (e) => setPasteText(e.target.value),
            style: { fontFamily: 'monospace', fontSize: '0.78rem' }
          }),
          React.createElement('div', { style: { display: 'flex', justifyContent: 'flex-end', gap: 8 } },
            React.createElement('button', { className: 'btn btn-ghost btn-xs', onClick: () => setShowPasteBox(false) }, 'Cancel'),
            React.createElement('button', { className: 'btn btn-primary btn-xs', onClick: handlePasteProcess }, 'Parse & Insert Rows')
          )
        ),

        // Error message banner
        errorMsg && React.createElement('div', {
          style: {
            background: 'rgba(239, 68, 68, 0.1)', color: '#dc2626', padding: '10px 20px',
            borderBottom: '1px solid rgba(239, 68, 68, 0.25)', fontSize: '0.82rem', fontWeight: 600,
            display: 'flex', alignItems: 'center', gap: 8
          }
        }, '⚠️ ', errorMsg),

        // Table Content (Powered by Shared CompactEditableGrid)
        React.createElement('div', {
          style: { flex: 1, overflow: 'hidden', padding: '12px 20px', display: 'flex', flexDirection: 'column' }
        },
          React.createElement(Grid || CompactEditableGrid, {
            columns: bulkAddColumns,
            rows: rows,
            onChangeRow: (rowIdx, field, val) => updateRow(rowIdx, field, val),
            onDeleteRow: (rowIdx) => removeRow(rowIdx),
            onAddRow: (count) => addRows(count),
            canAddRows: true,
            canDeleteRows: true,
            showAdvanced: showAdvanced,
            onToggleAdvanced: () => setShowAdvanced(!showAdvanced),
            maxHeight: 'calc(80vh - 180px)',
            emptyMessage: 'No products in batch. Click "+ Add Row" or paste rows from spreadsheet.'
          }),
          React.createElement('datalist', { id: 'bulk-cat-list' },
            existingCategories.map(c => React.createElement('option', { key: c, value: c }))
          )
        ),

        // Modal Footer
        React.createElement('div', {
          style: {
            padding: '14px 24px', borderTop: '1px solid var(--border)', background: 'var(--bg-card-header)',
            display: 'flex', alignItems: 'center', justifyContent: 'space-between'
          }
        },
          React.createElement('div', { style: { display: 'flex', gap: 8 } },
            React.createElement('button', {
              className: 'btn btn-outline btn-sm',
              onClick: () => addRows(1)
            }, '+ Add 1 Row'),
            React.createElement('button', {
              className: 'btn btn-outline btn-sm',
              onClick: () => addRows(5)
            }, '+ Add 5 Rows'),
            React.createElement('button', {
              className: 'btn btn-ghost btn-sm',
              onClick: () => setRows(rows.filter(r => r.name && r.name.trim()).concat([createEmptyRow()]))
            }, '🧹 Clean Empty')
          ),
          React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 10 } },
            React.createElement('span', { style: { fontSize: '0.8rem', color: 'var(--text-secondary)' } },
              `${rows.filter(r => r.name && r.name.trim()).length} valid product(s) ready`
            ),
            React.createElement('button', {
              className: 'btn btn-ghost',
              onClick: onClose,
              disabled: saving
            }, 'Cancel'),
            React.createElement('button', {
              className: 'btn btn-primary',
              disabled: saving || rows.filter(r => r.name && r.name.trim()).length === 0,
              onClick: handleSaveBatch,
              style: { fontWeight: 700 }
            }, saving ? '⏳ Creating Products...' : '💾 Save Batch (Atomic Import)')
          )
        )
      )
    );
  }

  // ═══════════════════════════════════════════════════════════════════
  // 5B. INVENTORY BULK EDIT MODAL (Reconciliation & Attribute Update)
  // ═══════════════════════════════════════════════════════════════════
  // Shared Archive Summary Renderer for Bulk Edit Review Modals
  function renderBulkDeletionSummarySection({
    deletionPreview,
    archiveConflicts,
    resolvingConflicts,
    resolveConflictResult,
    onResolveConflict,
    onResolveAllConflicts
  }) {
    if (!deletionPreview) return null;
    const archivable = deletionPreview.archivable || deletionPreview.deletable || [];
    const blocked = deletionPreview.blocked || [];
    if (archivable.length === 0 && blocked.length === 0) return null;

    const conflictProducts = (archiveConflicts && Array.isArray(archiveConflicts.products)) ? archiveConflicts.products : [];
    const totalEligible = archiveConflicts ? (archiveConflicts.totalEligibleConflicts || 0) : 0;
    const totalHistorical = archiveConflicts ? (archiveConflicts.totalHistoricalReferences || 0) : 0;

    return React.createElement('div', { style: { display: 'flex', flexDirection: 'column', gap: 12 } },
      resolveConflictResult && (resolveConflictResult.resolved?.length > 0 || resolveConflictResult.failed?.length > 0) && React.createElement('div', {
        style: {
          padding: '10px 12px',
          borderRadius: 8,
          background: resolveConflictResult.failed?.length > 0 ? 'rgba(245, 158, 11, 0.1)' : 'rgba(16, 185, 129, 0.1)',
          border: resolveConflictResult.failed?.length > 0 ? '1px solid rgba(245, 158, 11, 0.35)' : '1px solid rgba(16, 185, 129, 0.35)',
          fontSize: '0.78rem'
        }
      },
        resolveConflictResult.resolved?.length > 0 && React.createElement('div', { style: { color: '#047857', fontWeight: 600 } },
          `✓ Resolved ${resolveConflictResult.resolved.length} draft Purchase Order reference(s).`
        ),
        resolveConflictResult.failed?.length > 0 && React.createElement('div', { style: { color: '#b91c1c', marginTop: 4 } },
          resolveConflictResult.failed.map((f, idx) => React.createElement('div', { key: idx }, `⚠️ ${f.reference || ('PO-' + f.poId)}: ${f.reason}`))
        )
      ),

      archivable.length > 0 && React.createElement('div', {
        style: {
          padding: '12px 14px',
          borderRadius: 10,
          background: 'rgba(245, 158, 11, 0.08)',
          border: '1px solid rgba(245, 158, 11, 0.32)'
        }
      },
        React.createElement('h5', { style: { margin: '0 0 6px', fontSize: '0.88rem', fontWeight: 700, color: '#b45309' } },
          `📁 Ready to Archive (${archivable.length})`
        ),
        React.createElement('p', { style: { margin: '0 0 8px', fontSize: '0.78rem', color: 'var(--text-secondary)' } },
          `These products will be archived (not physically deleted). ${totalHistorical > 0 ? `${totalHistorical} historical reference group(s) will be preserved intact.` : 'Historical invoices, purchase orders, and stock reports remain intact.'}`
        ),
        React.createElement('ul', { style: { margin: 0, paddingLeft: 18, fontSize: '0.8rem', color: 'var(--text-primary)' } },
          archivable.map(item => React.createElement('li', { key: item.productId, style: { marginBottom: 3 } },
            React.createElement('strong', null, item.name),
            item.sku ? ` (SKU: ${item.sku})` : '',
            item.category ? ` • ${item.category}` : ''
          ))
        )
      ),

      blocked.length > 0 && React.createElement('div', {
        style: {
          padding: '12px 14px',
          borderRadius: 10,
          background: 'rgba(239, 68, 68, 0.06)',
          border: '1px solid rgba(239, 68, 68, 0.3)'
        }
      },
        React.createElement('div', { style: { display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 8, marginBottom: 8 } },
          React.createElement('h5', { style: { margin: 0, fontSize: '0.88rem', fontWeight: 700, color: '#b91c1c' } },
            `⚠️ Archive Conflicts Detected (${blocked.length} product(s))`
          ),
          totalEligible > 0 && typeof onResolveAllConflicts === 'function' && React.createElement('button', {
            type: 'button',
            className: 'btn btn-primary btn-xs',
            disabled: resolvingConflicts,
            onClick: onResolveAllConflicts,
            style: { fontWeight: 600 }
          }, resolvingConflicts ? 'Resolving...' : `⚡ Resolve All Eligible Conflicts (${totalEligible})`)
        ),
        React.createElement('div', { style: { display: 'flex', flexDirection: 'column', gap: 10 } },
          blocked.map(item => {
            const detail = conflictProducts.find(cp => cp.productId === item.productId);
            const activeList = detail ? (detail.activeConflicts || []) : [];
            const histList = detail ? (detail.historicalReferences || []) : [];
            return React.createElement('div', {
              key: item.productId,
              style: {
                padding: '10px 12px',
                borderRadius: 8,
                background: 'var(--bg-card, #fff)',
                border: '1px solid var(--border, #e2e8f0)',
                fontSize: '0.78rem'
              }
            },
              React.createElement('div', { style: { fontWeight: 700, marginBottom: 4 } },
                `${item.name}${item.sku ? ` (SKU: ${item.sku})` : ''}`
              ),
              detail && detail.summaryMessage && React.createElement('div', { style: { color: 'var(--text-secondary)', marginBottom: 8 } }, detail.summaryMessage),
              (activeList.length > 0 || histList.length > 0) && React.createElement('table', {
                style: { width: '100%', borderCollapse: 'collapse', fontSize: '0.75rem' }
              },
                React.createElement('thead', null,
                  React.createElement('tr', { style: { borderBottom: '1px solid var(--border, #e2e8f0)', textAlign: 'left', color: 'var(--text-secondary)' } },
                    React.createElement('th', { style: { padding: '4px 6px' } }, 'Reference'),
                    React.createElement('th', { style: { padding: '4px 6px' } }, 'Status'),
                    React.createElement('th', { style: { padding: '4px 6px', textAlign: 'right' } }, 'Available Action')
                  )
                ),
                React.createElement('tbody', null,
                  activeList.map((c, idx) => React.createElement('tr', { key: 'a-' + idx, style: { borderBottom: '1px solid var(--border, #f1f5f9)' } },
                    React.createElement('td', { style: { padding: '5px 6px', fontWeight: 600 } }, c.reference),
                    React.createElement('td', { style: { padding: '5px 6px', color: c.canResolve ? '#b45309' : '#b91c1c', fontWeight: 600 } }, c.status),
                    React.createElement('td', { style: { padding: '5px 6px', textAlign: 'right' } },
                      c.canResolve && typeof onResolveConflict === 'function'
                        ? React.createElement('button', {
                            type: 'button',
                            className: 'btn btn-outline btn-xs',
                            disabled: resolvingConflicts,
                            onClick: () => onResolveConflict(item.productId, c.referenceId),
                            style: { fontSize: '0.72rem' }
                          }, c.actionLabel || 'Remove from PO')
                        : React.createElement('span', { style: { color: '#b91c1c' } }, c.actionLabel || 'Complete or cancel PO first')
                    )
                  )),
                  histList.map((h, idx) => React.createElement('tr', { key: 'h-' + idx, style: { borderBottom: '1px solid var(--border, #f1f5f9)' } },
                    React.createElement('td', { style: { padding: '5px 6px' } }, h.reference),
                    React.createElement('td', { style: { padding: '5px 6px', color: '#047857' } }, h.status),
                    React.createElement('td', { style: { padding: '5px 6px', textAlign: 'right', color: 'var(--text-secondary)' } }, h.actionLabel || 'Preserve historical record')
                  ))
                )
              )
            );
          })
        )
      )
    );
  }

  // =========================================================================
  // Shared Full-Screen Bulk Edit Workspace Components
  // =========================================================================
  function BulkEditHeader({ icon = '📝', title, subtitle, onClose, closeLabel = '← Back' }) {
    return React.createElement('div', {
      className: 'bulk-edit-header',
      style: {
        padding: '12px 24px',
        borderBottom: '1px solid var(--border)',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'space-between',
        background: 'var(--bg-card-header, var(--bg-card))',
        flexShrink: 0
      }
    },
      React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 12 } },
        React.createElement('span', { style: { fontSize: '1.35rem', lineHeight: 1 } }, icon),
        React.createElement('div', null,
          React.createElement('h3', { style: { margin: 0, fontSize: '1.1rem', fontWeight: 700, color: 'var(--text-primary)' } }, title),
          subtitle && React.createElement('div', { style: { fontSize: '0.78rem', color: 'var(--text-secondary)', marginTop: 2 } }, subtitle)
        )
      ),
      React.createElement('button', {
        type: 'button',
        className: 'btn btn-ghost btn-sm',
        onClick: onClose,
        style: { fontSize: '0.85rem', fontWeight: 600, padding: '6px 12px', display: 'flex', alignItems: 'center', gap: 6 }
      }, closeLabel)
    );
  }

  function BulkEditToolbar({
    searchQuery,
    onSearchChange,
    searchPlaceholder = '🔍 Search product name, HSN, barcode...',
    selectedCategory,
    onCategoryChange,
    categories = [],
    includeUncategorized = false,
    extraFilters = null,
    showAdvanced = false,
    onToggleAdvanced,
    advancedLabel = 'Show Advanced Columns (SKU, Barcode)',
    displayedCount = 0,
    totalCount = 0,
    modifiedCount = 0
  }) {
    return React.createElement('div', {
      className: 'bulk-edit-toolbar',
      style: {
        padding: '10px 24px',
        borderBottom: '1px solid var(--border)',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'space-between',
        flexWrap: 'wrap',
        gap: 10,
        background: 'var(--bg-secondary, rgba(0,0,0,0.02))',
        flexShrink: 0
      }
    },
      React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 10, flexWrap: 'wrap', flex: 1 } },
        React.createElement('input', {
          type: 'text',
          placeholder: searchPlaceholder,
          className: 'form-control form-control-sm',
          style: { maxWidth: 260 },
          value: searchQuery,
          onChange: (e) => onSearchChange && onSearchChange(e.target.value)
        }),
        React.createElement('select', {
          className: 'form-control form-control-sm',
          style: { width: 'auto' },
          value: selectedCategory,
          onChange: (e) => onCategoryChange && onCategoryChange(e.target.value)
        },
          React.createElement('option', { value: 'ALL' }, 'All Categories'),
          includeUncategorized && React.createElement('option', { value: 'UNCATEGORIZED' }, '⚠️ UNCATEGORIZED'),
          categories.map(c => React.createElement('option', { key: c, value: c }, c))
        ),
        extraFilters,
        React.createElement('label', {
          style: { display: 'flex', alignItems: 'center', gap: 6, cursor: 'pointer', userSelect: 'none', margin: 0, fontSize: '0.8rem', fontWeight: 500 }
        },
          React.createElement('input', {
            type: 'checkbox',
            checked: showAdvanced,
            onChange: onToggleAdvanced
          }),
          advancedLabel
        )
      ),
      React.createElement('div', { style: { fontSize: '0.8rem', color: 'var(--text-secondary)', fontWeight: 500 } },
        `Showing ${displayedCount} of ${totalCount} products (${modifiedCount} modified)`
      )
    );
  }

  function BulkEditTable({
    totalRowsText,
    guidanceText = '💡 Tip: Arrow keys navigate cells. Enter moves down. Tab moves across. Paste (Ctrl+V / ⌘V) supports Excel / Sheets.',
    editingStatusText = null,
    gridProps,
    datalistId,
    categories = []
  }) {
    return React.createElement('div', {
      className: 'bulk-edit-table-area',
      style: {
        flex: 1,
        minHeight: 0,
        overflow: 'hidden',
        padding: '10px 24px',
        display: 'flex',
        flexDirection: 'column'
      }
    },
      React.createElement('div', {
        className: 'bulk-edit-info-row',
        style: {
          display: 'flex',
          justifyContent: 'space-between',
          alignItems: 'center',
          marginBottom: 8,
          fontSize: '0.76rem',
          color: 'var(--text-secondary)',
          flexShrink: 0,
          gap: 12,
          flexWrap: 'wrap'
        }
      },
        React.createElement('span', { style: { fontWeight: 600 } }, totalRowsText),
        editingStatusText && React.createElement('span', { style: { fontWeight: 600, color: 'var(--primary, #059669)' } }, editingStatusText),
        React.createElement('span', null, guidanceText)
      ),
      React.createElement('div', {
        style: { flex: 1, minHeight: 0, display: 'flex', flexDirection: 'column', overflow: 'hidden' }
      },
        React.createElement(Grid || CompactEditableGrid, Object.assign({}, gridProps, {
          maxHeight: '100%'
        }))
      ),
      datalistId && React.createElement('datalist', { id: datalistId },
        categories.map(c => React.createElement('option', { key: c, value: c }))
      )
    );
  }

  function BulkEditFooter({
    modifiedCount = 0,
    markedDeleteCount = 0,
    onClose,
    cancelLabel = 'Cancel',
    onReviewSave,
    saveLabel = '🔍 Review & Save Changes',
    savingLabel = '⏳ Checking...',
    saving = false,
    saveDisabled = false
  }) {
    const activeModified = Math.max(0, modifiedCount);
    return React.createElement('div', {
      className: 'bulk-edit-footer',
      style: {
        padding: '12px 24px',
        borderTop: '1px solid var(--border)',
        background: 'var(--bg-card-header, var(--bg-card))',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'space-between',
        flexShrink: 0
      }
    },
      React.createElement('div', { style: { fontSize: '0.82rem', color: 'var(--text-secondary)', fontWeight: 500 } },
        (activeModified > 0 || markedDeleteCount > 0)
          ? `✏️ ${activeModified} modified • 📁 ${markedDeleteCount} marked for archiving`
          : 'No modifications made yet. Click any cell to edit or mark rows for archiving.'
      ),
      React.createElement('div', { style: { display: 'flex', gap: 10, alignItems: 'center' } },
        React.createElement('button', {
          type: 'button',
          className: 'btn btn-ghost',
          onClick: onClose,
          disabled: saving
        }, cancelLabel),
        React.createElement('button', {
          type: 'button',
          className: 'btn btn-primary',
          disabled: saving || saveDisabled,
          onClick: onReviewSave,
          style: { fontWeight: 700 }
        }, saving ? savingLabel : saveLabel)
      )
    );
  }

  function BulkEditWorkspace({
    headerProps,
    toolbarProps,
    errorMsg,
    tableProps,
    footerProps,
    children
  }) {
    return React.createElement('div', {
      className: 'bulk-edit-fullscreen-workspace',
      style: {
        position: 'fixed',
        inset: 0,
        zIndex: 1050,
        width: '100vw',
        height: '100vh',
        display: 'flex',
        flexDirection: 'column',
        background: 'var(--bg-body, var(--bg-primary, #f8fafc))',
        color: 'var(--text-primary)',
        overflow: 'hidden'
      }
    },
      React.createElement(BulkEditHeader, headerProps),
      React.createElement(BulkEditToolbar, toolbarProps),
      errorMsg && React.createElement('div', {
        style: {
          background: 'rgba(239, 68, 68, 0.1)',
          color: '#dc2626',
          padding: '10px 24px',
          borderBottom: '1px solid rgba(239, 68, 68, 0.25)',
          fontSize: '0.82rem',
          fontWeight: 600,
          display: 'flex',
          alignItems: 'center',
          gap: 8,
          flexShrink: 0
        }
      }, '⚠️ ', errorMsg),
      React.createElement(BulkEditTable, tableProps),
      React.createElement(BulkEditFooter, footerProps),
      children
    );
  }

  function InventoryBulkEditModal({ products = [], categories = [], onClose, onSuccess }) {
    const [searchQuery, setSearchQuery] = useState('');
    const [selectedCategory, setSelectedCategory] = useState('ALL');
    const [showAdvanced, setShowAdvanced] = useState(false);
    const [draftChanges, setDraftChanges] = useState({}); // { [productId]: { field: val } }
    const [markedDeleteIds, setMarkedDeleteIds] = useState([]);
    const [deletionPreview, setDeletionPreview] = useState(null);
    const [archiveConflicts, setArchiveConflicts] = useState(null);
    const [resolvingConflicts, setResolvingConflicts] = useState(false);
    const [resolveConflictResult, setResolveConflictResult] = useState(null);
    const [archiveConfirmedIds, setArchiveConfirmedIds] = useState([]);
    const [saving, setSaving] = useState(false);
    const [errorMsg, setErrorMsg] = useState(null);
    const [showReviewModal, setShowReviewModal] = useState(false);

    // Initial products mapped to rows
    const initialRows = useMemo(() => {
      return (products || []).filter(p => p.inInventory !== false).map(p => ({
        id: p.id,
        name: p.name || '',
        category: p.category || '',
        unit: p.unit || 'pcs',
        stockQuantity: Number(p.stockQuantity || 0),
        physicalStockCount: '', // explicitly blank by default
        minStockLevel: p.minStockLevel != null ? Number(p.minStockLevel) : 5,
        costPrice: p.costPrice != null ? Number(p.costPrice) : '',
        price: p.price != null ? Number(p.price) : '',
        hsnCode: p.hsnCode || '',
        sku: p.sku || '',
        barcode: p.barcode || ''
      }));
    }, [products]);

    const [rows, setRows] = useState(initialRows);

    // Filter displayed rows
    const displayedRows = useMemo(() => {
      return rows.filter(r => {
        if (selectedCategory !== 'ALL' && (r.category || 'UNCATEGORIZED') !== selectedCategory) return false;
        if (searchQuery.trim()) {
          const q = searchQuery.toLowerCase().trim();
          const matchName = (r.name || '').toLowerCase().includes(q);
          const matchHsn = (r.hsnCode || '').toLowerCase().includes(q);
          const matchSku = (r.sku || '').toLowerCase().includes(q);
          const matchBarcode = (r.barcode || '').toLowerCase().includes(q);
          if (!matchName && !matchHsn && !matchSku && !matchBarcode) return false;
        }
        return true;
      });
    }, [rows, searchQuery, selectedCategory]);

    const updateRow = (rowIdx, field, val) => {
      const targetRow = displayedRows[rowIdx];
      if (!targetRow) return;
      const prodId = targetRow.id;

      setDraftChanges(prev => {
        const prodDraft = { ...(prev[prodId] || {}) };
        prodDraft[field] = val;
        return { ...prev, [prodId]: prodDraft };
      });

      setRows(prev => {
        return prev.map(r => {
          if (r.id === prodId) {
            return { ...r, [field]: val };
          }
          return r;
        });
      });
    };

    const modifiedTracker = (row, colKey) => {
      return Boolean(draftChanges[row.id] && draftChanges[row.id][colKey] !== undefined);
    };

    const invColumns = useMemo(() => [
      { key: 'name', label: 'Product Name', minWidth: 190, required: true, multiline: true },
      { key: 'category', label: 'Category', datalistId: 'inv-bulk-cat-list', width: 130 },
      { key: 'unit', label: 'Unit', width: 70 },
      {
        key: 'stockQuantity', label: 'Current Stock', width: 105, align: 'right', readOnly: true,
        format: (val) => Number(val || 0).toLocaleString()
      },
      {
        key: 'physicalStockCount', label: 'Physical Count', width: 125, align: 'right', type: 'number',
        placeholder: 'Enter count...'
      },
      {
        key: 'stockAdjustment', label: 'Adjustment (+/-)', width: 120, align: 'right', readOnly: true,
        format: (val, row) => {
          if (row.physicalStockCount === '' || row.physicalStockCount === null || row.physicalStockCount === undefined) {
            return '—';
          }
          const count = Number(row.physicalStockCount);
          if (isNaN(count)) return 'Invalid';
          const curr = Number(row.stockQuantity || 0);
          const delta = count - curr;
          if (delta === 0) return '0 (No change)';
          return (delta > 0 ? '+' : '') + delta.toLocaleString() + ' ' + (row.unit || '');
        }
      },
      { key: 'minStockLevel', label: 'Min Stock', width: 90, align: 'right', type: 'number' },
      { key: 'costPrice', label: 'Cost Price (₹)', width: 105, align: 'right', type: 'number' },
      { key: 'price', label: 'Selling Price (₹)', width: 105, align: 'right', type: 'number' },
      { key: 'hsnCode', label: 'HSN/SAC', width: 105 },
      // Advanced columns (hidden by default unless showAdvanced = true)
      { key: 'sku', label: 'SKU Code', isAdvanced: true, width: 110 },
      { key: 'barcode', label: 'Barcode', isAdvanced: true, width: 120 }
    ], []);

    // Summary of modifications
    const changedProductIds = Object.keys(draftChanges).map(Number);
    const reconciliationSummary = useMemo(() => {
      const stockAdjustments = [];
      const attributeChanges = [];

      const effectiveIds = changedProductIds.filter(id => !markedDeleteIds.includes(id));
      effectiveIds.forEach(id => {
        const prod = products.find(p => p.id === id);
        if (!prod) return;
        const changes = draftChanges[id] || {};

        if (changes.physicalStockCount !== undefined && changes.physicalStockCount !== '') {
          const newCount = Number(changes.physicalStockCount);
          const currStock = Number(prod.stockQuantity || 0);
          const delta = newCount - currStock;
          if (!isNaN(newCount) && delta !== 0) {
            stockAdjustments.push({
              prodId: id,
              prodName: prod.name,
              unit: prod.unit || 'pcs',
              prevStock: currStock,
              newStock: newCount,
              delta: delta
            });
          }
        }

        const attrKeys = Object.keys(changes).filter(k => k !== 'physicalStockCount');
        if (attrKeys.length > 0) {
          attributeChanges.push({
            prodId: id,
            prodName: prod.name,
            changes: attrKeys.map(k => ({
              field: k,
              oldVal: prod[k],
              newVal: changes[k]
            }))
          });
        }
      });

      return {
        totalProducts: effectiveIds.length,
        stockAdjustments,
        attributeChanges
      };
    }, [draftChanges, changedProductIds, markedDeleteIds, products]);

    const toggleMarkDelete = (rowIdx, row) => {
      const pid = row && row.id;
      if (!pid) return;
      setMarkedDeleteIds(prev => prev.includes(pid) ? prev.filter(id => id !== pid) : [...prev, pid]);
    };

    const isRowMarkedForDeletion = (row) => Boolean(row && markedDeleteIds.includes(row.id));

    const toggleArchiveFallbackId = (pid) => {
      setArchiveConfirmedIds(prev => prev.includes(pid) ? prev.filter(id => id !== pid) : [...prev, pid]);
    };

    const handlePreSaveCheck = async () => {
      setErrorMsg(null);
      const effectiveUpdateIds = changedProductIds.filter(id => !markedDeleteIds.includes(id));
      if (effectiveUpdateIds.length === 0 && markedDeleteIds.length === 0) {
        setErrorMsg('No modifications or archive selections made.');
        return;
      }

      // Pre-validation: check negative numbers only for rows not marked for deletion
      for (const id of effectiveUpdateIds) {
        const prod = products.find(p => p.id === id);
        const c = draftChanges[id];
        if (c.price !== undefined && c.price !== '' && Number(c.price) < 0) {
          setErrorMsg(`Product '${prod ? prod.name : id}': Selling price cannot be negative.`);
          return;
        }
        if (c.costPrice !== undefined && c.costPrice !== '' && Number(c.costPrice) < 0) {
          setErrorMsg(`Product '${prod ? prod.name : id}': Cost price cannot be negative.`);
          return;
        }
        if (c.minStockLevel !== undefined && c.minStockLevel !== '' && Number(c.minStockLevel) < 0) {
          setErrorMsg(`Product '${prod ? prod.name : id}': Min stock level cannot be negative.`);
          return;
        }
        if (c.physicalStockCount !== undefined && c.physicalStockCount !== '') {
          const num = Number(c.physicalStockCount);
          if (isNaN(num)) {
            setErrorMsg(`Product '${prod ? prod.name : id}': Invalid physical stock count.`);
            return;
          }
        }
      }

      if (markedDeleteIds.length > 0) {
        setSaving(true);
        setResolveConflictResult(null);
        try {
          const [preview, conflicts] = await Promise.all([
            API.products.previewBulkDeletion(markedDeleteIds),
            API.products.archiveConflicts ? API.products.archiveConflicts(markedDeleteIds) : Promise.resolve(null)
          ]);
          setDeletionPreview(preview || { deletable: [], blocked: [] });
          setArchiveConflicts(conflicts);
          setArchiveConfirmedIds([]);
        } catch (err) {
          setErrorMsg(err.message || 'Failed to validate product archiving.');
          setSaving(false);
          return;
        } finally {
          setSaving(false);
        }
      } else {
        setDeletionPreview(null);
        setArchiveConflicts(null);
        setArchiveConfirmedIds([]);
      }

      setShowReviewModal(true);
    };

    const handleConfirmSave = async () => {
      setSaving(true);
      setErrorMsg(null);
      try {
        const effectiveUpdateIds = changedProductIds.filter(id => !markedDeleteIds.includes(id));
        const updates = effectiveUpdateIds.map(id => {
          const changes = draftChanges[id] || {};
          const original = products.find(p => p.id === id);
          const row = { productId: id };

          // Optimistic concurrency protection: expectedCurrentStock
          if (original) {
            row.expectedCurrentStock = Number(original.stockQuantity || 0);
          }

          if (changes.name !== undefined) row.name = (changes.name || '').trim();
          if (changes.category !== undefined) row.category = (changes.category || '').trim();
          if (changes.unit !== undefined) row.unit = (changes.unit || 'pcs').trim();
          if (changes.price !== undefined && changes.price !== '') row.price = Number(changes.price);
          if (changes.costPrice !== undefined && changes.costPrice !== '') row.costPrice = Number(changes.costPrice);
          if (changes.minStockLevel !== undefined && changes.minStockLevel !== '') row.minStockLevel = Number(changes.minStockLevel);
          if (changes.hsnCode !== undefined) row.hsnCode = (changes.hsnCode || '').trim();

          // Only include SKU/Barcode if explicitly edited via Advanced Columns!
          if (changes.sku !== undefined) row.sku = (changes.sku || '').trim();
          if (changes.barcode !== undefined) row.barcode = (changes.barcode || '').trim();

          // Physical Stock Count
          if (changes.physicalStockCount !== undefined && changes.physicalStockCount !== '') {
            row.physicalStockCount = Number(changes.physicalStockCount);
            row.reconciliationNote = 'Bulk inventory reconciliation: Physical count '
              + row.physicalStockCount + ' ' + (original ? original.unit || 'pcs' : '');
          }

          return row;
        });

        const archiveIds = deletionPreview
          ? (deletionPreview.archivable || deletionPreview.deletable || []).map(d => d.productId)
          : [];
        const payload = archiveIds.length > 0
          ? { updates, archiveFallbackIds: archiveIds }
          : updates;

        const resp = await API.products.updateBulk(payload);
        if (typeof showToast === 'function') {
          showToast(resp.message || `Successfully updated ${resp.updatedCount || updates.length} inventory products!`, 'success');
        }
        setShowReviewModal(false);
        if (onSuccess) onSuccess();
      } catch (err) {
        console.error('Inventory bulk edit save error:', err);
        setErrorMsg(err.message || 'Failed to save bulk inventory changes.');
        setShowReviewModal(false);
      } finally {
        setSaving(false);
      }
    };

    return React.createElement(BulkEditWorkspace, {
      headerProps: {
        icon: '📝',
        title: 'Bulk Inventory Edit & Stock Reconciliation',
        subtitle: 'Reconcile physical stock counts, adjust prices, categories, and min stock levels. All stock changes generate authoritative Stock Movement records.',
        onClose: onClose
      },
      toolbarProps: {
        searchQuery: searchQuery,
        onSearchChange: setSearchQuery,
        searchPlaceholder: '🔍 Search product name, HSN, barcode...',
        selectedCategory: selectedCategory,
        onCategoryChange: setSelectedCategory,
        categories: categories,
        showAdvanced: showAdvanced,
        onToggleAdvanced: () => setShowAdvanced(!showAdvanced),
        advancedLabel: 'Show Advanced Columns (SKU, Barcode)',
        displayedCount: displayedRows.length,
        totalCount: rows.length,
        modifiedCount: changedProductIds.length
      },
      errorMsg: errorMsg,
      tableProps: {
        totalRowsText: `${displayedRows.length} rows total`,
        editingStatusText: changedProductIds.length > 0 ? `${changedProductIds.length} modified` : null,
        datalistId: 'inv-bulk-cat-list',
        categories: categories,
        gridProps: {
          columns: invColumns,
          rows: displayedRows,
          onChangeRow: updateRow,
          onToggleRowDeletion: toggleMarkDelete,
          isRowMarkedForDeletion: isRowMarkedForDeletion,
          modifiedTracker: modifiedTracker,
          showAdvanced: showAdvanced,
          canAddRows: false,
          canDeleteRows: false,
          emptyMessage: 'No inventory products found.'
        }
      },
      footerProps: {
        modifiedCount: changedProductIds.filter(id => !markedDeleteIds.includes(id)).length,
        markedDeleteCount: markedDeleteIds.length,
        onClose: onClose,
        onReviewSave: handlePreSaveCheck,
        saving: saving,
        saveDisabled: changedProductIds.length === 0 && markedDeleteIds.length === 0
      }
    },

        // Review Diff Confirmation Modal
        showReviewModal && React.createElement('div', {
          style: {
            position: 'fixed', top: 0, left: 0, right: 0, bottom: 0,
            background: 'rgba(0, 0, 0, 0.75)', backdropFilter: 'blur(3px)',
            display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 1200, padding: 16
          }
        },
          React.createElement('div', {
            className: 'card',
            style: {
              width: '90vw', maxWidth: 750, maxHeight: '85vh',
              display: 'flex', flexDirection: 'column', padding: 0,
              background: 'var(--bg-card)', borderRadius: 12, overflow: 'hidden'
            }
          },
            React.createElement('div', {
              style: { padding: '16px 20px', borderBottom: '1px solid var(--border)', background: 'var(--bg-card-header)', display: 'flex', justifyContent: 'space-between', alignItems: 'center' }
            },
              React.createElement('div', { style: { fontWeight: 700, fontSize: '1.05rem', display: 'flex', alignItems: 'center', gap: 8 } },
                '⚠️ Confirm Bulk Inventory & Reconciliation Updates'
              ),
              React.createElement('button', { className: 'btn btn-ghost btn-sm', onClick: () => setShowReviewModal(false) }, '✕')
            ),
            React.createElement('div', { style: { padding: '16px 20px', overflowY: 'auto', flex: 1, display: 'flex', flexDirection: 'column', gap: 14 } },
              React.createElement('div', { style: { fontSize: '0.85rem', color: 'var(--text-secondary)' } },
                'Please verify the modifications below. Authoritative stock balances will be adjusted and recorded in the Stock Movement Ledger with reference ',
                React.createElement('strong', null, 'BULK_RECONCILE'), '.'
              ),
              reconciliationSummary.stockAdjustments.length > 0 && React.createElement('div', null,
                React.createElement('h5', { style: { margin: '0 0 8px', fontSize: '0.9rem', fontWeight: 700, color: '#10b981' } },
                  `📦 Physical Stock Adjustments (${reconciliationSummary.stockAdjustments.length} items)`
                ),
                React.createElement('table', { className: 'data-table', style: { width: '100%', fontSize: '0.8rem' } },
                  React.createElement('thead', null,
                    React.createElement('tr', null,
                      React.createElement('th', null, 'Product'),
                      React.createElement('th', { style: { textAlign: 'right' } }, 'Prev Stock'),
                      React.createElement('th', { style: { textAlign: 'right' } }, 'New Count'),
                      React.createElement('th', { style: { textAlign: 'right' } }, 'Adjustment')
                    )
                  ),
                  React.createElement('tbody', null,
                    reconciliationSummary.stockAdjustments.map(item => React.createElement('tr', { key: item.prodId },
                      React.createElement('td', { style: { fontWeight: 600 } }, item.prodName),
                      React.createElement('td', { style: { textAlign: 'right' } }, item.prevStock + ' ' + item.unit),
                      React.createElement('td', { style: { textAlign: 'right', fontWeight: 700 } }, item.newStock + ' ' + item.unit),
                      React.createElement('td', {
                        style: {
                          textAlign: 'right', fontWeight: 700,
                          color: item.delta > 0 ? '#10b981' : '#ef4444'
                        }
                      }, (item.delta > 0 ? '+' : '') + item.delta + ' ' + item.unit)
                    ))
                  )
                )
              ),
              reconciliationSummary.attributeChanges.length > 0 && React.createElement('div', null,
                React.createElement('h5', { style: { margin: '0 0 8px', fontSize: '0.9rem', fontWeight: 700, color: 'var(--text-primary)' } },
                  `🏷️ Catalog Attribute Updates (${reconciliationSummary.attributeChanges.length} items)`
                ),
                React.createElement('ul', { style: { margin: 0, paddingLeft: 18, fontSize: '0.8rem', color: 'var(--text-secondary)' } },
                  reconciliationSummary.attributeChanges.map(item => React.createElement('li', { key: item.prodId, style: { marginBottom: 4 } },
                    React.createElement('strong', null, item.prodName), ': ',
                    item.changes.map(c => `${c.field} (${c.oldVal || 'None'} → ${c.newVal})`).join(', ')
                  ))
                )
              ),
              renderBulkDeletionSummarySection({
                deletionPreview,
                archiveConflicts,
                resolvingConflicts,
                resolveConflictResult,
                onResolveConflict: (productId, poId) => {
                  if (!API.products.resolveArchiveConflicts) return;
                  setResolvingConflicts(true);
                  API.products.resolveArchiveConflicts([{ productId, poId, action: 'REMOVE_FROM_PO' }])
                    .then(async (res) => {
                      setResolveConflictResult(res);
                      const [preview, conflicts] = await Promise.all([
                        API.products.previewBulkDeletion(markedDeleteIds),
                        API.products.archiveConflicts(markedDeleteIds)
                      ]);
                      setDeletionPreview(preview || { deletable: [], blocked: [] });
                      setArchiveConflicts(conflicts);
                    })
                    .catch(err => setErrorMsg(err.message || 'Failed to resolve archive conflict.'))
                    .finally(() => setResolvingConflicts(false));
                },
                onResolveAllConflicts: () => {
                  if (!API.products.resolveArchiveConflicts) return;
                  const list = [];
                  ((archiveConflicts && archiveConflicts.products) || []).forEach(p => {
                    (p.activeConflicts || []).forEach(c => {
                      if (c.canResolve) list.push({ productId: p.productId, poId: c.referenceId, action: c.action || 'REMOVE_FROM_PO' });
                    });
                  });
                  if (list.length === 0) return;
                  setResolvingConflicts(true);
                  API.products.resolveArchiveConflicts(list)
                    .then(async (res) => {
                      setResolveConflictResult(res);
                      const [preview, conflicts] = await Promise.all([
                        API.products.previewBulkDeletion(markedDeleteIds),
                        API.products.archiveConflicts(markedDeleteIds)
                      ]);
                      setDeletionPreview(preview || { deletable: [], blocked: [] });
                      setArchiveConflicts(conflicts);
                    })
                    .catch(err => setErrorMsg(err.message || 'Failed to resolve archive conflicts.'))
                    .finally(() => setResolvingConflicts(false));
                }
              })
            ),
            React.createElement('div', {
              style: { padding: '14px 20px', borderTop: '1px solid var(--border)', background: 'var(--bg-card-header)', display: 'flex', justifyContent: 'flex-end', gap: 10 }
            },
              React.createElement('button', { className: 'btn btn-outline', onClick: () => setShowReviewModal(false), disabled: saving }, 'Back to Editing'),
              React.createElement('button', {
                className: 'btn btn-primary',
                onClick: handleConfirmSave,
                disabled: saving || (
                  changedProductIds.filter(id => !markedDeleteIds.includes(id)).length === 0
                  && (!deletionPreview || ((deletionPreview.archivable || deletionPreview.deletable || []).length === 0))
                ),
                style: { fontWeight: 700 }
              },
                saving ? '⏳ Applying Changes...' : '✓ Confirm & Apply Changes'
              )
            )
          )
        )
    );
  }

  // ═══════════════════════════════════════════════════════════════════
  // 5C. PRODUCT MASTER BULK EDIT MODAL
  // ═══════════════════════════════════════════════════════════════════
  function ProductMasterBulkEditModal({ products = [], categories = [], parties = [], onClose, onSuccess, initialProductId = null }) {
    const [searchQuery, setSearchQuery] = useState('');
    const [selectedCategory, setSelectedCategory] = useState('ALL');
    const [statusFilter, setStatusFilter] = useState('ALL'); // 'ALL' | 'IN_INVENTORY' | 'NOT_IN_INVENTORY'
    const inventoryFilter = statusFilter;
    const setInventoryFilter = setStatusFilter;
    const [needsSetupOnly, setNeedsSetupOnly] = useState(false);
    const [showAdvanced, setShowAdvanced] = useState(false);
    const [draftChanges, setDraftChanges] = useState({}); // { [productId]: { field: val, ... } }
    const [markedDeleteIds, setMarkedDeleteIds] = useState([]);
    const [deletionPreview, setDeletionPreview] = useState(null);
    const [archiveConflicts, setArchiveConflicts] = useState(null);
    const [resolvingConflicts, setResolvingConflicts] = useState(false);
    const [resolveConflictResult, setResolveConflictResult] = useState(null);
    const [archiveConfirmedIds, setArchiveConfirmedIds] = useState([]);
    const [saving, setSaving] = useState(false);
    const [errorMsg, setErrorMsg] = useState(null);
    const [showReviewModal, setShowReviewModal] = useState(false);
    const [showUnsavedPrompt, setShowUnsavedPrompt] = useState(false);

    // Initial products mapped to rows
    const initialRows = useMemo(() => {
      return (products || []).map(p => {
        const rawTrack = p.trackInInventory !== undefined ? p.trackInInventory : p.inInventory;
        const trackVal = rawTrack !== '' && rawTrack != null ? (rawTrack === true || rawTrack === 'true' || rawTrack === 1) : Boolean(p.inInventory);
        return {
          id: p.id,
          name: p.name || '',
          hsnCode: p.hsnCode || '',
          category: p.category || '',
          price: p.price != null ? Number(p.price) : '',
          costPrice: p.costPrice != null ? Number(p.costPrice) : '',
          minStockLevel: p.minStockLevel != null ? Number(p.minStockLevel) : 5,
          unit: p.unit || 'pcs',
          gstPercentage: String(p.gstPercentage ?? '0'),
          preferredPartyId: String(p.preferredPartyId || ''),
          trackInInventory: String(trackVal),
          stockQuantity: Number(p.stockQuantity || 0),
          sku: p.sku || '',
          barcode: p.barcode || ''
        };
      });
    }, [products]);

    const [rows, setRows] = useState(initialRows);

    // If initialProductId was provided, set initial filter or highlight
    useEffect(() => {
      if (initialProductId) {
        const target = products.find(p => p.id === initialProductId);
        if (target && target.name) {
          setSearchQuery(target.name);
        }
      }
    }, [initialProductId, products]);

    // Check if a product needs setup
    const isNeedsSetup = (r) => {
      const noCat = !r.category || r.category.trim() === '' || r.category.trim().toUpperCase() === 'UNCATEGORIZED';
      const noCost = r.costPrice == null || r.costPrice === '' || Number(r.costPrice) <= 0;
      return noCat || noCost;
    };

    const needsSetupCount = useMemo(() => {
      return rows.filter(isNeedsSetup).length;
    }, [rows]);

    // Columns definition
    const masterColumns = useMemo(() => [
      { key: 'name', label: 'Product Name', required: true, minWidth: 200, multiline: true },
      { key: 'hsnCode', label: 'HSN/SAC Code', width: 110 },
      { key: 'category', label: 'Category', datalistId: 'pm-bulk-cat-list', width: 140 },
      { key: 'price', label: 'Base Price (₹)', type: 'number', width: 110, align: 'right' },
      { key: 'costPrice', label: 'Cost Price (₹)', type: 'number', width: 110, align: 'right' },
      { key: 'minStockLevel', label: 'Min Stock', type: 'number', width: 95, align: 'right' },
      { key: 'unit', label: 'Unit', width: 80 },
      {
        key: 'gstPercentage', label: 'GST %', type: 'select', width: 85, align: 'right',
        options: [
          { value: '0', label: '0%' },
          { value: '5', label: '5%' },
          { value: '12', label: '12%' },
          { value: '18', label: '18%' },
          { value: '28', label: '28%' }
        ]
      },
      {
        key: 'preferredPartyId', label: 'Preferred Vendor', type: 'select', width: 150,
        options: [
          { value: '', label: 'None' },
          ...parties.map(p => ({ value: String(p.id), label: p.name || p.canonicalName }))
        ]
      },
      {
        key: 'trackInInventory', label: 'Track Stock', type: 'select', width: 130,
        options: [
          { value: 'true', label: 'Yes (Tracked)' },
          { value: 'false', label: 'No (Catalog Only)' }
        ]
      },
      {
        key: 'stockQuantity', label: 'Stock', width: 75, align: 'right', readOnly: true,
        format: (val, row) => {
          if (row.trackInInventory === 'false' || row.trackInInventory === false) return 'Catalog';
          return Number(val || 0).toLocaleString();
        }
      },
      // Advanced columns (hidden by default unless showAdvanced = true)
      { key: 'sku', label: 'SKU Code', isAdvanced: true, width: 110 },
      { key: 'barcode', label: 'Barcode', isAdvanced: true, width: 120 }
    ], [parties]);

    const masterBulkEditColumns = masterColumns;

    // Filter displayed rows
    const filteredRows = useMemo(() => {
      return rows.filter(r => {
        if (selectedCategory === 'UNCATEGORIZED') {
          if (r.category && r.category.trim() !== '' && r.category.trim().toUpperCase() !== 'UNCATEGORIZED') return false;
        } else if (selectedCategory !== 'ALL') {
          if ((r.category || '').trim() !== selectedCategory) return false;
        }

        if (statusFilter === 'IN_INVENTORY' && r.trackInInventory !== 'true' && r.trackInInventory !== true) return false;
        if (statusFilter === 'NOT_IN_INVENTORY' && (r.trackInInventory === 'true' || r.trackInInventory === true)) return false;

        if (needsSetupOnly && !isNeedsSetup(r)) return false;

        if (searchQuery.trim()) {
          const q = searchQuery.toLowerCase().trim();
          const matchName = (r.name || '').toLowerCase().includes(q);
          const matchHsn = (r.hsnCode || '').toLowerCase().includes(q);
          const matchSku = (r.sku || '').toLowerCase().includes(q);
          const matchBarcode = (r.barcode || '').toLowerCase().includes(q);
          if (!matchName && !matchHsn && !matchSku && !matchBarcode) return false;
        }
        return true;
      });
    }, [rows, searchQuery, selectedCategory, statusFilter, needsSetupOnly]);

    const displayedRows = filteredRows;

    // Update row cell
    const updateRow = (rowIdx, field, val) => {
      const targetRow = displayedRows[rowIdx];
      if (!targetRow) return;
      const prodId = targetRow.id;
      const origProd = products.find(p => p.id === prodId) || {};

      let origVal = origProd[field];
      if (field === 'trackInInventory') {
        origVal = String(Boolean(origProd.inInventory));
      } else if (field === 'gstPercentage') {
        origVal = String(origProd.gstPercentage ?? '0');
      } else if (field === 'preferredPartyId') {
        origVal = String(origProd.preferredPartyId || '');
      }

      setDraftChanges(prev => {
        const prodDraft = { ...(prev[prodId] || {}) };
        const isSame = (String(val ?? '').trim() === String(origVal ?? '').trim()) || (val === origVal);
        if (isSame) {
          delete prodDraft[field];
        } else {
          prodDraft[field] = val;
        }
        const next = { ...prev };
        if (Object.keys(prodDraft).length === 0) {
          delete next[prodId];
        } else {
          next[prodId] = prodDraft;
        }
        return next;
      });

      setRows(prev => {
        return prev.map(r => {
          if (r.id === prodId) {
            return { ...r, [field]: val };
          }
          return r;
        });
      });
    };

    const modifiedTracker = (row, colKey) => {
      return Boolean(draftChanges[row.id] && draftChanges[row.id][colKey] !== undefined);
    };

    // Modification tracking
    const changedProductIds = useMemo(() => Object.keys(draftChanges).map(Number), [draftChanges]);
    const totalChangesCount = useMemo(() => {
      let count = 0;
      Object.values(draftChanges).forEach(obj => { count += Object.keys(obj).length; });
      return count;
    }, [draftChanges]);

    const partyMap = useMemo(() => {
      const map = {};
      parties.forEach(pt => { map[pt.id] = pt.name || `Vendor #${pt.id}`; });
      return map;
    }, [parties]);

    // Diff details for Review modal
    const reviewDiffs = useMemo(() => {
      const diffs = [];
      let catChanges = 0;
      let priceChanges = 0;
      let inventoryChanges = 0;

      const FIELD_LABELS = {
        name: 'Product Name',
        sku: 'SKU Code',
        barcode: 'Barcode',
        category: 'Category',
        price: 'Base Price',
        costPrice: 'Cost Price',
        minStockLevel: 'Min Stock Level',
        unit: 'Unit',
        hsnCode: 'HSN/SAC Code',
        gstPercentage: 'GST %',
        preferredPartyId: 'Preferred Vendor',
        trackInInventory: 'Track Stock'
      };

      const effectiveUpdateIds = changedProductIds.filter(id => !markedDeleteIds.includes(id));
      effectiveUpdateIds.forEach(prodId => {
        const prod = products.find(x => x.id === prodId);
        if (!prod) return;
        const changes = draftChanges[prodId] || {};
        Object.keys(changes).forEach(field => {
          const oldVal = prod[field];
          const newVal = changes[field];
          if (field === 'category') catChanges++;
          if (field === 'price' || field === 'costPrice') priceChanges++;
          if (field === 'trackInInventory') inventoryChanges++;

          let oldDisplay = oldVal != null ? String(oldVal) : '—';
          let newDisplay = newVal != null ? String(newVal) : '—';

          if (field === 'price' || field === 'costPrice') {
            oldDisplay = fmtCurrency(oldVal || 0);
            newDisplay = fmtCurrency(newVal || 0);
          } else if (field === 'preferredPartyId') {
            oldDisplay = oldVal ? (partyMap[oldVal] || `Vendor #${oldVal}`) : 'None';
            newDisplay = newVal ? (partyMap[newVal] || `Vendor #${newVal}`) : 'None';
          } else if (field === 'category') {
            oldDisplay = oldVal || 'UNCATEGORIZED';
            newDisplay = newVal || 'UNCATEGORIZED';
          } else if (field === 'trackInInventory') {
            oldDisplay = prod.inInventory ? 'Yes (Tracked)' : 'No (Catalog Only)';
            newDisplay = (newVal === 'true' || newVal === true) ? 'Yes (Tracked)' : 'No (Catalog Only)';
          }

          diffs.push({
            prodId,
            prodName: prod.name,
            sku: prod.hsnCode ? `HSN: ${prod.hsnCode}` : (prod.sku ? `SKU: ${prod.sku}` : 'No HSN/SAC'),
            field,
            label: FIELD_LABELS[field] || field,
            oldDisplay,
            newDisplay
          });
        });
      });

      return {
        diffs,
        totalProducts: effectiveUpdateIds.length,
        catChanges,
        priceChanges,
        inventoryChanges
      };
    }, [changedProductIds, markedDeleteIds, draftChanges, products, partyMap]);

    const toggleMarkDelete = (rowIdx, row) => {
      const pid = row && row.id;
      if (!pid) return;
      setMarkedDeleteIds(prev => prev.includes(pid) ? prev.filter(id => id !== pid) : [...prev, pid]);
    };

    const isRowMarkedForDeletion = (row) => Boolean(row && markedDeleteIds.includes(row.id));

    const toggleArchiveFallbackId = (pid) => {
      setArchiveConfirmedIds(prev => prev.includes(pid) ? prev.filter(id => id !== pid) : [...prev, pid]);
    };

    const handlePreSaveCheck = async () => {
      setErrorMsg(null);
      const effectiveUpdateIds = changedProductIds.filter(id => !markedDeleteIds.includes(id));
      if (effectiveUpdateIds.length === 0 && markedDeleteIds.length === 0) {
        setErrorMsg('No modifications or archive selections made. Edit cells or mark rows for archiving to save.');
        return;
      }

      // Validations (skip rows marked for deletion)
      for (const id of effectiveUpdateIds) {
        const prod = products.find(p => p.id === id);
        const c = draftChanges[id] || {};
        const pName = prod ? prod.name : `Product #${id}`;
        if (c.name !== undefined && !c.name.trim()) {
          setErrorMsg(`'${pName}': Product name cannot be empty.`);
          return;
        }
        if (c.price !== undefined && c.price !== '' && (isNaN(Number(c.price)) || Number(c.price) < 0)) {
          setErrorMsg(`'${pName}': Base selling price cannot be negative.`);
          return;
        }
        if (c.costPrice !== undefined && c.costPrice !== '' && (isNaN(Number(c.costPrice)) || Number(c.costPrice) < 0)) {
          setErrorMsg(`'${pName}': Cost price cannot be negative.`);
          return;
        }
        if (c.minStockLevel !== undefined && c.minStockLevel !== '' && (isNaN(Number(c.minStockLevel)) || Number(c.minStockLevel) < 0)) {
          setErrorMsg(`'${pName}': Min stock level cannot be negative.`);
          return;
        }
      }

      if (markedDeleteIds.length > 0) {
        setSaving(true);
        setResolveConflictResult(null);
        try {
          const [preview, conflicts] = await Promise.all([
            API.products.previewBulkDeletion(markedDeleteIds),
            API.products.archiveConflicts ? API.products.archiveConflicts(markedDeleteIds) : Promise.resolve(null)
          ]);
          setDeletionPreview(preview || { deletable: [], blocked: [] });
          setArchiveConflicts(conflicts);
          setArchiveConfirmedIds([]);
        } catch (err) {
          setErrorMsg(err.message || 'Failed to validate product archiving.');
          setSaving(false);
          return;
        } finally {
          setSaving(false);
        }
      } else {
        setDeletionPreview(null);
        setArchiveConflicts(null);
        setArchiveConfirmedIds([]);
      }

      setShowReviewModal(true);
    };

    const handleConfirmSave = async () => {
      setSaving(true);
      setErrorMsg(null);
      try {
        const effectiveUpdateIds = changedProductIds.filter(id => !markedDeleteIds.includes(id));
        const updates = effectiveUpdateIds.map(id => {
          const changes = draftChanges[id] || {};
          const original = products.find(p => p.id === id);
          const row = { productId: id };

          if (original) {
            row.expectedCurrentStock = Number(original.stockQuantity || 0);
          }

          if (changes.name !== undefined) row.name = (changes.name || '').trim();
          if (changes.category !== undefined) row.category = (changes.category || '').trim();
          if (changes.unit !== undefined) row.unit = (changes.unit || 'pcs').trim();
          if (changes.price !== undefined && changes.price !== '') row.price = Number(changes.price);
          if (changes.costPrice !== undefined && changes.costPrice !== '') row.costPrice = Number(changes.costPrice);
          if (changes.minStockLevel !== undefined && changes.minStockLevel !== '') row.minStockLevel = Number(changes.minStockLevel);
          if (changes.hsnCode !== undefined) row.hsnCode = (changes.hsnCode || '').trim();
          if (changes.gstPercentage !== undefined) row.gstPercentage = Number(changes.gstPercentage);
          if (changes.preferredPartyId !== undefined) {
            row.preferredPartyId = changes.preferredPartyId ? Number(changes.preferredPartyId) : null;
          }
          if (changes.trackInInventory !== undefined) {
            row.trackInInventory = (changes.trackInInventory === 'true' || changes.trackInInventory === true);
          }

          // Only include SKU/Barcode if explicitly edited via Advanced Columns!
          if (changes.sku !== undefined) row.sku = (changes.sku || '').trim();
          if (changes.barcode !== undefined) row.barcode = (changes.barcode || '').trim();

          return row;
        });

        const archiveIds = deletionPreview
          ? (deletionPreview.archivable || deletionPreview.deletable || []).map(d => d.productId)
          : [];
        const payload = archiveIds.length > 0
          ? { updates, archiveFallbackIds: archiveIds }
          : updates;

        const resp = await API.products.updateBulk(payload);
        if (typeof showToast === 'function') {
          showToast(resp.message || `Successfully updated ${resp.updatedCount || updates.length} product master records!`, 'success');
        }
        setShowReviewModal(false);
        if (onSuccess) onSuccess();
      } catch (err) {
        console.error('Product Master bulk edit save error:', err);
        setErrorMsg(err.message || 'Failed to save product master changes.');
        setShowReviewModal(false);
      } finally {
        setSaving(false);
      }
    };

    const handleRequestClose = () => {
      if (totalChangesCount > 0) {
        setShowUnsavedPrompt(true);
      } else if (markedDeleteIds.length > 0) {
        setShowUnsavedPrompt(true);
      } else {
        onClose();
      }
    };

    return React.createElement(BulkEditWorkspace, {
      headerProps: {
        icon: '📝',
        title: 'Product Master Bulk Edit',
        subtitle: 'Edit multiple product records directly across prices, categories, HSN, tax, and inventory settings.',
        onClose: handleRequestClose
      },
      toolbarProps: {
        searchQuery: searchQuery,
        onSearchChange: setSearchQuery,
        searchPlaceholder: '🔍 Search product name, HSN, barcode...',
        selectedCategory: selectedCategory,
        onCategoryChange: setSelectedCategory,
        categories: categories,
        includeUncategorized: true,
        extraFilters: React.createElement(React.Fragment, null,
          React.createElement('select', {
            className: 'form-control form-control-sm',
            style: { width: 'auto' },
            value: inventoryFilter,
            onChange: (e) => setInventoryFilter(e.target.value)
          },
            React.createElement('option', { value: 'ALL' }, 'All Status'),
            React.createElement('option', { value: 'IN_INVENTORY' }, '📦 In Inventory'),
            React.createElement('option', { value: 'NOT_IN_INVENTORY' }, '📄 Catalog Only')
          ),
          React.createElement('button', {
            type: 'button',
            className: `btn ${needsSetupOnly ? 'btn-primary' : 'btn-outline'} btn-sm`,
            onClick: () => setNeedsSetupOnly(!needsSetupOnly),
            style: { display: 'flex', alignItems: 'center', gap: 4 }
          }, `⚠️ Needs Setup (${needsSetupCount})`)
        ),
        showAdvanced: showAdvanced,
        onToggleAdvanced: () => setShowAdvanced(!showAdvanced),
        advancedLabel: 'Show Advanced Columns (SKU, Barcode)',
        displayedCount: filteredRows.length,
        totalCount: products.length,
        modifiedCount: changedProductIds.length
      },
      errorMsg: errorMsg,
      tableProps: {
        totalRowsText: `${filteredRows.length} rows total`,
        editingStatusText: changedProductIds.length > 0 ? `${changedProductIds.length} modified` : null,
        datalistId: 'pm-bulk-cat-list',
        categories: categories,
        gridProps: {
          columns: masterBulkEditColumns,
          rows: filteredRows,
          onChangeRow: updateRow,
          onToggleRowDeletion: toggleMarkDelete,
          isRowMarkedForDeletion: isRowMarkedForDeletion,
          modifiedTracker: modifiedTracker,
          showAdvanced: showAdvanced,
          canAddRows: false,
          canDeleteRows: false,
          emptyMessage: 'No products match the selected criteria.'
        }
      },
      footerProps: {
        modifiedCount: changedProductIds.filter(id => !markedDeleteIds.includes(id)).length,
        markedDeleteCount: markedDeleteIds.length,
        onClose: handleRequestClose,
        onReviewSave: handlePreSaveCheck,
        saving: saving,
        saveDisabled: changedProductIds.length === 0 && markedDeleteIds.length === 0
      }
    },

        // Review Diff Confirmation Modal
        showReviewModal && React.createElement('div', {
          style: {
            position: 'fixed', top: 0, left: 0, right: 0, bottom: 0,
            background: 'rgba(0, 0, 0, 0.75)', backdropFilter: 'blur(3px)',
            display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 1200, padding: 16
          }
        },
          React.createElement('div', {
            className: 'card',
            style: {
              width: '90vw', maxWidth: 820, maxHeight: '88vh',
              display: 'flex', flexDirection: 'column', padding: 0,
              background: 'var(--bg-card)', borderRadius: 12, overflow: 'hidden'
            }
          },
            React.createElement('div', {
              style: { padding: '16px 20px', borderBottom: '1px solid var(--border)', background: 'var(--bg-card-header)', display: 'flex', justifyContent: 'space-between', alignItems: 'center' }
            },
              React.createElement('div', { style: { fontWeight: 700, fontSize: '1.05rem', display: 'flex', alignItems: 'center', gap: 8 } },
                '🔍 Review Bulk Product Master Changes'
              ),
              React.createElement('button', { className: 'btn btn-ghost btn-sm', onClick: () => setShowReviewModal(false) }, '✕')
            ),
            React.createElement('div', { style: { padding: '16px 20px', overflowY: 'auto', flex: 1, display: 'flex', flexDirection: 'column', gap: 14 } },
              React.createElement('div', { style: { fontSize: '0.85rem', color: 'var(--text-secondary)' } },
                'Inspect the modified fields before confirming atomic persistence to the database.'
              ),
              // Summary Metrics Cards
              React.createElement('div', { style: { display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(150px, 1fr))', gap: 10 } },
                React.createElement('div', { className: 'card', style: { padding: '10px 14px' } },
                  React.createElement('div', { style: { fontSize: '0.75rem', color: 'var(--text-secondary)' } }, 'Products Changed'),
                  React.createElement('div', { style: { fontSize: '1.3rem', fontWeight: 700, color: '#6366f1' } }, reviewDiffs.totalProducts)
                ),
                React.createElement('div', { className: 'card', style: { padding: '10px 14px' } },
                  React.createElement('div', { style: { fontSize: '0.75rem', color: 'var(--text-secondary)' } }, 'Category Updates'),
                  React.createElement('div', { style: { fontSize: '1.3rem', fontWeight: 700 } }, reviewDiffs.catChanges)
                ),
                React.createElement('div', { className: 'card', style: { padding: '10px 14px' } },
                  React.createElement('div', { style: { fontSize: '0.75rem', color: 'var(--text-secondary)' } }, 'Price/Cost Changes'),
                  React.createElement('div', { style: { fontSize: '1.3rem', fontWeight: 700 } }, reviewDiffs.priceChanges)
                ),
                React.createElement('div', { className: 'card', style: { padding: '10px 14px' } },
                  React.createElement('div', { style: { fontSize: '0.75rem', color: 'var(--text-secondary)' } }, 'Inventory Onboardings'),
                  React.createElement('div', { style: { fontSize: '1.3rem', fontWeight: 700, color: '#10b981' } }, reviewDiffs.inventoryChanges)
                )
              ),
              // Detailed Diff Table
              React.createElement('div', { style: { overflowY: 'auto', flex: 1, border: '1px solid var(--border)', borderRadius: 6 } },
                React.createElement('table', { className: 'data-table', style: { width: '100%', margin: 0, fontSize: '0.82rem' } },
                  React.createElement('thead', null,
                    React.createElement('tr', null,
                      React.createElement('th', null, 'Product'),
                      React.createElement('th', null, 'Field'),
                      React.createElement('th', null, 'Original Value'),
                      React.createElement('th', null, 'New Value')
                    )
                  ),
                  React.createElement('tbody', null,
                    reviewDiffs.diffs.map((d, i) => React.createElement('tr', { key: i },
                      React.createElement('td', null,
                        React.createElement('div', { style: { fontWeight: 600 } }, d.prodName),
                        React.createElement('div', { style: { fontSize: '0.72rem', color: 'var(--text-secondary)' } }, `SKU: ${d.sku}`)
                      ),
                      React.createElement('td', null,
                        React.createElement('span', { className: 'badge', style: { fontSize: '0.75rem' } }, d.label)
                      ),
                      React.createElement('td', { style: { color: 'var(--text-secondary)', textDecoration: 'line-through' } }, d.oldDisplay),
                      React.createElement('td', { style: { fontWeight: 700, color: '#10b981' } }, d.newDisplay)
                    ))
                  )
                )
              ),
              renderBulkDeletionSummarySection({
                deletionPreview,
                archiveConflicts,
                resolvingConflicts,
                resolveConflictResult,
                onResolveConflict: (productId, poId) => {
                  if (!API.products.resolveArchiveConflicts) return;
                  setResolvingConflicts(true);
                  API.products.resolveArchiveConflicts([{ productId, poId, action: 'REMOVE_FROM_PO' }])
                    .then(async (res) => {
                      setResolveConflictResult(res);
                      const [preview, conflicts] = await Promise.all([
                        API.products.previewBulkDeletion(markedDeleteIds),
                        API.products.archiveConflicts(markedDeleteIds)
                      ]);
                      setDeletionPreview(preview || { deletable: [], blocked: [] });
                      setArchiveConflicts(conflicts);
                    })
                    .catch(err => setErrorMsg(err.message || 'Failed to resolve archive conflict.'))
                    .finally(() => setResolvingConflicts(false));
                },
                onResolveAllConflicts: () => {
                  if (!API.products.resolveArchiveConflicts) return;
                  const list = [];
                  ((archiveConflicts && archiveConflicts.products) || []).forEach(p => {
                    (p.activeConflicts || []).forEach(c => {
                      if (c.canResolve) list.push({ productId: p.productId, poId: c.referenceId, action: c.action || 'REMOVE_FROM_PO' });
                    });
                  });
                  if (list.length === 0) return;
                  setResolvingConflicts(true);
                  API.products.resolveArchiveConflicts(list)
                    .then(async (res) => {
                      setResolveConflictResult(res);
                      const [preview, conflicts] = await Promise.all([
                        API.products.previewBulkDeletion(markedDeleteIds),
                        API.products.archiveConflicts(markedDeleteIds)
                      ]);
                      setDeletionPreview(preview || { deletable: [], blocked: [] });
                      setArchiveConflicts(conflicts);
                    })
                    .catch(err => setErrorMsg(err.message || 'Failed to resolve archive conflicts.'))
                    .finally(() => setResolvingConflicts(false));
                }
              })
            ),
            React.createElement('div', {
              style: { padding: '14px 20px', borderTop: '1px solid var(--border)', background: 'var(--bg-card-header)', display: 'flex', justifyContent: 'space-between', alignItems: 'center' }
            },
              React.createElement('button', { className: 'btn btn-ghost', onClick: () => setShowReviewModal(false), disabled: saving }, '⬅️ Back to Editing'),
              React.createElement('button', {
                className: 'btn btn-primary',
                onClick: handleConfirmSave,
                disabled: saving || (
                  changedProductIds.filter(id => !markedDeleteIds.includes(id)).length === 0
                  && (!deletionPreview || ((deletionPreview.archivable || deletionPreview.deletable || []).length === 0))
                ),
                style: { fontWeight: 700, padding: '10px 24px' }
              },
                saving ? '⏳ Persisting Changes...' : '💾 Confirm & Save Changes'
              )
            )
          )
        ),

        // Unsaved changes confirmation dialog
        showUnsavedPrompt && React.createElement('div', {
          style: {
            position: 'fixed', top: 0, left: 0, right: 0, bottom: 0,
            background: 'rgba(0, 0, 0, 0.75)', backdropFilter: 'blur(3px)',
            display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 1300, padding: 16
          }
        },
          React.createElement('div', {
            className: 'card',
            style: { maxWidth: 440, width: '100%', padding: '24px 28px', display: 'flex', flexDirection: 'column', gap: 16 }
          },
            React.createElement('h4', { style: { margin: 0, fontSize: '1.1rem', fontWeight: 700 } }, '⚠️ Unsaved Changes'),
            React.createElement('p', { style: { margin: 0, color: 'var(--text-secondary)', fontSize: '0.9rem' } },
              `You have ${totalChangesCount} unsaved field changes across ${changedProductIds.length} product(s). If you close the modal, these draft changes will be discarded.`
            ),
            React.createElement('div', { style: { display: 'flex', justifyContent: 'flex-end', gap: 10, marginTop: 10 } },
              React.createElement('button', {
                className: 'btn btn-ghost',
                onClick: () => setShowUnsavedPrompt(false)
              }, 'Continue Editing'),
              React.createElement('button', {
                className: 'btn btn-danger',
                onClick: () => {
                  setShowUnsavedPrompt(false);
                  onClose();
                }
              }, 'Discard & Close')
            )
          )
        )
    );
  }

  // ═══════════════════════════════════════════════════════════════════
  // 6. PRICING PROFILES & CATEGORY MATRIX MANAGEMENT
  // ═══════════════════════════════════════════════════════════════════
  function PricingProfileManager() {
    const [profiles, setProfiles] = useState([]);
    const [rules, setRules] = useState([]);
    const [categories, setCategories] = useState([]);
    const [products, setProducts] = useState([]);
    const [loading, setLoading] = useState(true);
    const [savingMatrix, setSavingMatrix] = useState(false);
    const [simProfileId, setSimProfileId] = useState(null);
    const [effectivePriceMap, setEffectivePriceMap] = useState({});

    // Profile form modal state
    const [showProfileModal, setShowProfileModal] = useState(false);
    const [editProfile, setEditProfile] = useState(null);
    const [profileForm, setProfileForm] = useState({
      name: '',
      code: '',
      description: '',
      isDefault: false,
      isActive: true
    });

    // Local matrix edits state: { `${category}__${profileId}`: { adjustmentType: 'PERCENT'|'FIXED', adjustmentValue: number } }
    const [matrixEdits, setMatrixEdits] = useState({});
    const [pricingSubTab, setPricingSubTab] = useState('PROFILES');
    const [simPage, setSimPage] = useState(1);
    const simPageSize = 8;

    const loadAll = useCallback(async () => {
      setLoading(true);
      try {
        const [profList, ruleList, catList, prodList] = await Promise.all([
          API.pricingProfiles.list(),
          API.categoryPricingRules.list().catch(() => []),
          API.products.categories().catch(() => []),
          API.products.list().catch(() => [])
        ]);

        setProfiles(profList || []);
        setRules(ruleList || []);
        setProducts(prodList || []);

        // Aggregate unique categories from both products and explicit category rules
        const catSet = new Set(catList || []);
        (prodList || []).forEach(p => { if (p.category) catSet.add(p.category.trim()); });
        (ruleList || []).forEach(r => { if (r.categoryName) catSet.add(r.categoryName.trim()); });
        const allCats = Array.from(catSet).sort();
        setCategories(allCats);

        // Populate matrixEdits map from rules
        const map = {};
        (ruleList || []).forEach(r => {
          if (r.categoryName && r.pricingProfileId) {
            const key = `${r.categoryName.trim()}__${r.pricingProfileId}`;
            map[key] = {
              operator: r.operator || '+',
              adjustmentType: r.adjustmentType || 'PERCENT',
              adjustmentValue: r.adjustmentValue != null ? String(r.adjustmentValue) : '0'
            };
          }
        });
        setMatrixEdits(map);

        // Default simulation profile to first default or first profile
        const defProf = (profList || []).find(p => p.isDefault) || (profList || [])[0];
        if (defProf && !simProfileId) {
          setSimProfileId(defProf.id);
        }
      } catch (err) {
        console.error('Failed to load pricing profiles and rules:', err);
        if (typeof showToast === 'function') showToast('Failed to load pricing profiles', 'error');
      } finally {
        setLoading(false);
      }
    }, [simProfileId]);

    useEffect(() => {
      loadAll();
    }, [loadAll]);

    // Load effective prices when simulator profile changes
    useEffect(() => {
      if (simProfileId) {
        API.products.getEffectivePrices(simProfileId)
          .then(res => {
            if (res && res.effectivePrices) {
              setEffectivePriceMap(res.effectivePrices);
            }
          })
          .catch(err => console.error('Failed to fetch effective prices:', err));
      }
    }, [simProfileId, rules]);

    const handleOpenCreateProfile = () => {
      setEditProfile(null);
      setProfileForm({
        name: '',
        code: '',
        description: '',
        isDefault: false,
        isActive: true
      });
      setShowProfileModal(true);
    };

    const handleOpenEditProfile = (p) => {
      setEditProfile(p);
      setProfileForm({
        name: p.name || '',
        code: p.code || '',
        description: p.description || '',
        isDefault: Boolean(p.isDefault),
        isActive: p.isActive != null ? p.isActive : true
      });
      setShowProfileModal(true);
    };

    const handleSaveProfile = async () => {
      if (!profileForm.name || !profileForm.name.trim()) {
        if (typeof showToast === 'function') showToast('Profile name is required', 'warning');
        return;
      }
      try {
        if (editProfile) {
          await API.pricingProfiles.update(editProfile.id, profileForm);
          if (typeof showToast === 'function') showToast('Pricing profile updated', 'success');
        } else {
          await API.pricingProfiles.create(profileForm);
          if (typeof showToast === 'function') showToast('Pricing profile created', 'success');
        }
        setShowProfileModal(false);
        loadAll();
      } catch (err) {
        console.error(err);
        if (typeof showToast === 'function') showToast(err.message || 'Failed to save profile', 'error');
      }
    };

    const handleDeleteProfile = async (id, name) => {
      if (!confirm(`Are you sure you want to delete pricing profile "${name}"? All associated category rules will also be deleted.`)) {
        return;
      }
      try {
        await API.pricingProfiles.delete(id);
        if (typeof showToast === 'function') showToast('Pricing profile deleted', 'success');
        loadAll();
      } catch (err) {
        console.error(err);
        if (typeof showToast === 'function') showToast(err.message || 'Failed to delete profile', 'error');
      }
    };

    const matrixContainerRef = React.useRef(null);
    const profileModalRef = React.useRef(null);

    const focusMatrixControl = (catIdx, profIdx, controlType = 'input') => {
      const container = matrixContainerRef.current;
      if (!container) return;
      const tableRows = container.querySelectorAll('.category-matrix-table tbody tr');
      const targetRow = tableRows[catIdx];
      if (!targetRow) return;
      const cells = targetRow.querySelectorAll('td');
      // cells[0] is the category header TD, so profile cells start at cells[profIdx + 1]
      const targetCell = cells[profIdx + 1];
      if (!targetCell) return;
      const selects = targetCell.querySelectorAll('select');
      let target;
      if (controlType === 'operator') {
        target = selects[0];
      } else if (controlType === 'select') {
        target = selects[1] || selects[0];
      } else {
        target = targetCell.querySelector('input');
      }
      if (target) {
        target.focus();
        if (target.select) target.select();
      }
    };

    const handleMatrixKeyDown = (e, catIdx, profIdx, controlType) => {
      if ((e.ctrlKey || e.metaKey) && e.key === 'Enter') {
        e.preventDefault();
        handleSaveCategoryMatrix();
        return;
      }

      const numCats = categories.length;
      const numProfs = profiles.length;

      if (e.key === 'Enter') {
        e.preventDefault();
        if (controlType === 'operator') {
          focusMatrixControl(catIdx, profIdx, 'input');
        } else if (controlType === 'input') {
          focusMatrixControl(catIdx, profIdx, 'select');
        } else {
          // From select (adjustment type): move to next profile or next row
          if (profIdx < numProfs - 1) {
            focusMatrixControl(catIdx, profIdx + 1, 'operator');
          } else if (catIdx < numCats - 1) {
            focusMatrixControl(catIdx + 1, 0, 'operator');
          } else {
            handleSaveCategoryMatrix();
          }
        }
      } else if (e.key === 'ArrowUp') {
        if (catIdx > 0) {
          e.preventDefault();
          focusMatrixControl(catIdx - 1, profIdx, controlType);
        }
      } else if (e.key === 'ArrowDown') {
        if (catIdx < numCats - 1) {
          e.preventDefault();
          focusMatrixControl(catIdx + 1, profIdx, controlType);
        }
      } else if (e.key === 'ArrowRight') {
        const isInput = controlType === 'input';
        const atEnd = !isInput || (e.target.selectionStart === e.target.value.length);
        if (atEnd) {
          if (controlType === 'operator') {
            e.preventDefault();
            focusMatrixControl(catIdx, profIdx, 'input');
          } else if (controlType === 'input') {
            e.preventDefault();
            focusMatrixControl(catIdx, profIdx, 'select');
          } else if (controlType === 'select') {
            if (profIdx < numProfs - 1) {
              e.preventDefault();
              focusMatrixControl(catIdx, profIdx + 1, 'operator');
            } else if (catIdx < numCats - 1) {
              e.preventDefault();
              focusMatrixControl(catIdx + 1, 0, 'operator');
            }
          }
        }
      } else if (e.key === 'ArrowLeft') {
        const isInput = controlType === 'input';
        const atStart = !isInput || (e.target.selectionStart === 0);
        if (atStart) {
          if (controlType === 'select') {
            e.preventDefault();
            focusMatrixControl(catIdx, profIdx, 'input');
          } else if (controlType === 'input') {
            e.preventDefault();
            focusMatrixControl(catIdx, profIdx, 'operator');
          } else if (controlType === 'operator') {
            if (profIdx > 0) {
              e.preventDefault();
              focusMatrixControl(catIdx, profIdx - 1, 'select');
            } else if (catIdx > 0) {
              e.preventDefault();
              focusMatrixControl(catIdx - 1, numProfs - 1, 'select');
            }
          }
        }
      }
    };

    const updateMatrixCell = (category, profileId, field, value) => {
      const key = `${category}__${profileId}`;
      setMatrixEdits(prev => {
        const curr = prev[key] || { operator: '+', adjustmentType: 'PERCENT', adjustmentValue: '0' };
        return {
          ...prev,
          [key]: { ...curr, [field]: value }
        };
      });
    };

    const handleSaveCategoryMatrix = async () => {
      setSavingMatrix(true);
      try {
        const rulesList = [];
        categories.forEach(cat => {
          profiles.forEach(prof => {
            const key = `${cat}__${prof.id}`;
            const cell = matrixEdits[key];
            if (cell) {
              const valNum = parseFloat(cell.adjustmentValue) || 0;
              // Save rule if configured
              rulesList.push({
                categoryName: cat,
                pricingProfileId: prof.id,
                operator: cell.operator || '+',
                adjustmentType: cell.adjustmentType || 'PERCENT',
                adjustmentValue: valNum
              });
            }
          });
        });

        const saved = await API.categoryPricingRules.save(rulesList);
        setRules(saved || []);
        if (typeof showToast === 'function') showToast('Category Pricing Matrix saved successfully!', 'success');
        // Refresh simulator
        if (simProfileId) {
          API.products.getEffectivePrices(simProfileId).then(res => {
            if (res && res.effectivePrices) setEffectivePriceMap(res.effectivePrices);
          });
        }
      } catch (err) {
        console.error(err);
        if (typeof showToast === 'function') showToast(err.message || 'Failed to save category pricing matrix', 'error');
      } finally {
        setSavingMatrix(false);
      }
    };

    const simTotalPages = Math.max(1, Math.ceil(products.length / simPageSize));
    const safeSimPage = Math.min(simPage, simTotalPages);
    const paginatedSimProducts = products.slice((safeSimPage - 1) * simPageSize, safeSimPage * simPageSize);

    return React.createElement('div', { style: { display: 'flex', flexDirection: 'column', gap: 10, height: '100%' } },
      // Subtab Segmented Bar
      React.createElement('div', {
        className: 'card',
        style: {
          padding: '8px 14px', marginBottom: 2, display: 'flex',
          justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 10
        }
      },
        React.createElement('div', { style: { display: 'flex', gap: 8, alignItems: 'center' } },
          React.createElement('button', {
            className: `btn btn-sm ${pricingSubTab === 'PROFILES' ? 'btn-primary' : 'btn-outline'}`,
            style: { padding: '4px 12px', fontSize: '0.82rem', fontWeight: 600 },
            onClick: () => setPricingSubTab('PROFILES')
          }, `🏷️ Pricing Profiles (${profiles.length})`),
          React.createElement('button', {
            className: `btn btn-sm ${pricingSubTab === 'MATRIX' ? 'btn-primary' : 'btn-outline'}`,
            style: { padding: '4px 12px', fontSize: '0.82rem', fontWeight: 600 },
            onClick: () => setPricingSubTab('MATRIX')
          }, `📊 Category Matrix (${categories.length} Categories)`),
          React.createElement('button', {
            className: `btn btn-sm ${pricingSubTab === 'SIMULATOR' ? 'btn-primary' : 'btn-outline'}`,
            style: { padding: '4px 12px', fontSize: '0.82rem', fontWeight: 600 },
            onClick: () => setPricingSubTab('SIMULATOR')
          }, '🔮 Live Effective Simulator')
        ),
        pricingSubTab === 'PROFILES' && React.createElement('button', {
          className: 'btn btn-sm btn-primary',
          onClick: handleOpenCreateProfile,
          style: { display: 'flex', alignItems: 'center', gap: 6, fontWeight: 700 }
        }, '+ New Pricing Profile'),
        pricingSubTab === 'MATRIX' && React.createElement('button', {
          className: 'btn btn-sm btn-primary',
          disabled: savingMatrix,
          onClick: handleSaveCategoryMatrix,
          style: { fontWeight: 700, display: 'flex', alignItems: 'center', gap: 6 }
        }, savingMatrix ? '⏳ Saving Matrix...' : '💾 Save Category Pricing Matrix'),
        pricingSubTab === 'SIMULATOR' && React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 8 } },
          React.createElement('label', { style: { fontSize: '0.8rem', fontWeight: 600 } }, 'Profile:'),
          React.createElement('select', {
            className: 'form-control form-control-sm',
            style: { width: 'auto', fontWeight: 600, height: 28, fontSize: '0.78rem' },
            value: simProfileId || '',
            onChange: (e) => setSimProfileId(parseInt(e.target.value, 10))
          },
            profiles.map(p => React.createElement('option', { key: p.id, value: p.id },
              `${p.name} ${p.isDefault ? '(Default)' : `(${p.code})`}`
            ))
          )
        )
      ),

      // Tab 1: Pricing Profiles Cards
      pricingSubTab === 'PROFILES' && React.createElement('div', {
        className: 'card firm-table-card',
        style: { padding: '14px 18px' }
      },
        React.createElement('div', {
          style: {
            display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(260px, 1fr))', gap: 12
          }
        },
          loading ? React.createElement('div', { style: { padding: 20, color: 'var(--text-secondary)' } }, 'Loading profiles...') :
            profiles.map(p => React.createElement('div', {
              key: p.id,
              className: 'card',
              style: {
                padding: '12px 14px', background: 'var(--bg-secondary)', border: p.isDefault ? '1.5px solid #6366f1' : '1px solid var(--border)',
                borderRadius: 10, position: 'relative', display: 'flex', flexDirection: 'column', justifyContent: 'space-between'
              }
            },
              React.createElement('div', null,
                React.createElement('div', { style: { display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 } },
                  React.createElement('div', { style: { fontWeight: 700, fontSize: '0.92rem', color: 'var(--text-primary)' } }, p.name),
                  React.createElement('div', { style: { display: 'flex', gap: 4 } },
                    p.isDefault && React.createElement('span', {
                      className: 'badge',
                      style: { background: 'rgba(99, 102, 241, 0.15)', color: '#4f46e5', fontWeight: 700, fontSize: '0.68rem' }
                    }, '★ DEFAULT'),
                    !p.isActive && React.createElement('span', {
                      className: 'badge',
                      style: { background: 'rgba(239, 68, 68, 0.1)', color: '#ef4444', fontSize: '0.68rem' }
                    }, 'INACTIVE')
                  )
                ),
                React.createElement('div', { style: { fontSize: '0.72rem', color: 'var(--text-secondary)', marginTop: 4, fontFamily: 'monospace' } },
                  `Code: ${p.code || 'N/A'}`
                ),
                React.createElement('div', { style: { fontSize: '0.76rem', color: 'var(--text-secondary)', marginTop: 4, minHeight: 28 } },
                  p.description || 'No description provided.'
                )
              ),
              React.createElement('div', {
                style: {
                  display: 'flex', alignItems: 'center', justifyContent: 'flex-end', gap: 6, marginTop: 8,
                  borderTop: '1px solid var(--border)', paddingTop: 6
                }
              },
                React.createElement('button', {
                  className: 'btn btn-ghost btn-xs',
                  onClick: () => handleOpenEditProfile(p)
                }, '✏️ Edit'),
                !p.isDefault && React.createElement('button', {
                  className: 'btn btn-ghost btn-xs',
                  style: { color: '#ef4444' },
                  onClick: () => handleDeleteProfile(p.id, p.name)
                }, '🗑️ Delete')
              )
            ))
        )
      ),

      // Tab 2: Category Pricing Adjustment Matrix
      pricingSubTab === 'MATRIX' && React.createElement('div', {
        className: 'card firm-table-card',
        ref: matrixContainerRef,
        style: { display: 'flex', flexDirection: 'column' }
      },
        React.createElement('div', { style: { padding: '8px 14px', background: 'var(--bg-secondary)', borderBottom: '1px solid var(--border)', fontSize: '0.76rem', color: 'var(--text-secondary)' } },
          '💡 Configure category adjustments using +, -, ×, or ÷ with percentage (%) or fixed rupee (₹) amounts. Press Enter or Arrow keys to move between cells. Ctrl+Enter to save.'
        ),
        categories.length === 0 ? React.createElement('div', {
          style: { padding: 30, textAlign: 'center', color: 'var(--text-secondary)' }
        }, 'No categories found. Create products with categories to populate the matrix.') :
          React.createElement('div', { className: 'table-container' },
            React.createElement('table', { className: 'data-table category-matrix-table', style: { width: '100%', margin: 0, fontSize: '0.82rem' } },
              React.createElement('thead', null,
                React.createElement('tr', null,
                  React.createElement('th', { style: { minWidth: 160, background: 'var(--bg-secondary)', fontWeight: 700 } }, 'Category Name'),
                  profiles.map(p => React.createElement('th', {
                    key: p.id,
                    style: { minWidth: 260, textAlign: 'center', background: p.isDefault ? 'rgba(99, 102, 241, 0.08)' : 'inherit' }
                  },
                    React.createElement('div', { style: { fontWeight: 700, color: 'var(--text-primary)' } }, p.name),
                    React.createElement('div', { style: { fontSize: '0.7rem', color: 'var(--text-secondary)', fontWeight: 400 } },
                      p.isDefault ? '(Default Base)' : p.code
                    )
                  ))
                )
              ),
              React.createElement('tbody', null,
                categories.map((cat, catIdx) => React.createElement('tr', { key: cat },
                  React.createElement('td', { style: { fontWeight: 600, background: 'var(--bg-secondary)', color: 'var(--text-primary)' } },
                    `📁 ${cat}`
                  ),
                  profiles.map((prof, profIdx) => {
                    const key = `${cat}__${prof.id}`;
                    const cell = matrixEdits[key] || { operator: '+', adjustmentType: 'PERCENT', adjustmentValue: '0' };
                    const isPct = (cell.adjustmentType || 'PERCENT') === 'PERCENT';
                    const numVal = parseFloat(cell.adjustmentValue) || 0;
                    const op = cell.operator || '+';
                    return React.createElement('td', {
                      key: prof.id,
                      style: {
                        textAlign: 'center', verticalAlign: 'middle',
                        background: prof.isDefault ? 'rgba(99, 102, 241, 0.02)' : 'inherit'
                      }
                    },
                      React.createElement('div', {
                        style: {
                          display: 'inline-flex',
                          alignItems: 'center',
                          gap: 4,
                          background: 'var(--bg-card)',
                          padding: '3px 6px',
                          borderRadius: 6,
                          border: '1px solid var(--border)'
                        }
                      },
                        // 1. Label: Base Price
                        React.createElement('span', {
                          style: {
                            fontSize: '0.74rem',
                            color: 'var(--text-secondary)',
                            fontWeight: 600,
                            whiteSpace: 'nowrap',
                            marginRight: 2
                          }
                        }, 'Base Price'),

                        // 2. Operator Select: +, −, ×, ÷
                        React.createElement('select', {
                          className: 'form-control form-control-sm',
                          title: 'Arithmetic Operator (+, −, ×, ÷)',
                          style: {
                            width: 'auto',
                            minWidth: 46,
                            padding: '2px 4px',
                            height: 25,
                            fontSize: '0.80rem',
                            fontWeight: 700,
                            textAlign: 'center',
                            cursor: 'pointer',
                            color: op === '+' ? '#10b981' : (op === '-' ? '#ef4444' : (op === '*' ? '#6366f1' : '#f59e0b'))
                          },
                          value: op,
                          onChange: (e) => updateMatrixCell(cat, prof.id, 'operator', e.target.value),
                          onKeyDown: (e) => handleMatrixKeyDown(e, catIdx, profIdx, 'operator')
                        },
                          React.createElement('option', { value: '+' }, '+ Addition'),
                          React.createElement('option', { value: '-' }, '− Subtraction'),
                          React.createElement('option', { value: '*' }, '× Multiplication'),
                          React.createElement('option', { value: '/' }, '÷ Division')
                        ),

                        // 3. Value Input
                        React.createElement('input', {
                          type: 'number',
                          step: 'any',
                          placeholder: '0',
                          className: 'form-control form-control-sm',
                          style: {
                            width: 58,
                            textAlign: 'right',
                            padding: '2px 4px',
                            height: 25,
                            fontSize: '0.80rem',
                            fontWeight: numVal !== 0 ? 700 : 400,
                            color: op === '+' ? '#10b981' : (op === '-' ? '#ef4444' : (op === '*' ? '#6366f1' : '#f59e0b'))
                          },
                          value: cell.adjustmentValue != null ? cell.adjustmentValue : '',
                          onChange: (e) => updateMatrixCell(cat, prof.id, 'adjustmentValue', e.target.value),
                          onFocus: (e) => { if (e.target && e.target.select) e.target.select(); },
                          onKeyDown: (e) => handleMatrixKeyDown(e, catIdx, profIdx, 'input')
                        }),

                        // 4. Type Select: % or ₹
                        React.createElement('select', {
                          className: 'form-control form-control-sm',
                          title: 'Adjustment Mode (% or ₹)',
                          style: { width: 44, padding: '2px 3px', height: 25, fontSize: '0.75rem', fontWeight: 600, cursor: 'pointer' },
                          value: cell.adjustmentType || 'PERCENT',
                          onChange: (e) => updateMatrixCell(cat, prof.id, 'adjustmentType', e.target.value),
                          onKeyDown: (e) => handleMatrixKeyDown(e, catIdx, profIdx, 'select')
                        },
                          React.createElement('option', { value: 'PERCENT' }, '%'),
                          React.createElement('option', { value: 'FIXED' }, '₹')
                        )
                      )
                    );
                  })
                ))
              )
            )
          )
      ),

      // Tab 3: Live Effective Price Simulator
      pricingSubTab === 'SIMULATOR' && React.createElement('div', {
        className: 'card firm-table-card'
      },
        React.createElement('div', { className: 'table-container' },
          React.createElement('table', { className: 'data-table', style: { width: '100%', margin: 0, fontSize: '0.8rem' } },
            React.createElement('thead', null,
              React.createElement('tr', null,
                React.createElement('th', null, 'Product Name'),
                React.createElement('th', null, 'HSN/SAC Code'),
                React.createElement('th', null, 'Category'),
                React.createElement('th', { style: { textAlign: 'right' } }, 'Base Price (₹)'),
                React.createElement('th', { style: { textAlign: 'center' } }, 'Applied Rule'),
                React.createElement('th', { style: { textAlign: 'right', color: '#4f46e5' } }, 'Effective Selling Price (₹)')
              )
            ),
            React.createElement('tbody', null,
              paginatedSimProducts.map(prod => {
                const base = Number(prod.price || 0);
                const appliedRule = (rules || []).find(r => r.pricingProfileId === simProfileId && r.categoryName && prod.category && r.categoryName.trim().toLowerCase() === prod.category.trim().toLowerCase());

                // Calculate effective price: use map if present, or compute following exact calculation semantics
                let effective;
                if (effectivePriceMap[prod.id] != null) {
                  effective = Number(effectivePriceMap[prod.id]);
                } else if (appliedRule) {
                  const adjVal = Number(appliedRule.adjustmentValue || 0);
                  const isFixed = appliedRule.adjustmentType === 'FIXED';
                  const op = appliedRule.operator || '+';
                  if (isFixed) {
                    if (op === '-') effective = base - adjVal;
                    else if (op === '*') effective = base * adjVal;
                    else if (op === '/') effective = adjVal !== 0 ? (base / adjVal) : base;
                    else effective = base + adjVal;
                  } else {
                    if (op === '-') effective = base - (base * adjVal / 100);
                    else if (op === '*') effective = base * (adjVal / 100);
                    else if (op === '/') effective = adjVal !== 0 ? (base * 100 / adjVal) : base;
                    else effective = base + (base * adjVal / 100);
                  }
                } else {
                  effective = base;
                }
                const diff = effective - base;

                return React.createElement('tr', { key: prod.id },
                  React.createElement('td', { style: { fontWeight: 600 } }, prod.name),
                  React.createElement('td', { style: { color: 'var(--text-secondary)' } }, prod.hsnCode || prod.sku || '—'),
                  React.createElement('td', null,
                    prod.category ? React.createElement('span', { className: 'badge', style: { fontSize: '0.72rem' } }, prod.category) : '—'
                  ),
                  React.createElement('td', { style: { textAlign: 'right', fontWeight: 600 } }, fmtCurrency(prod.price)),
                  React.createElement('td', { style: { textAlign: 'center' } },
                    (() => {
                      if (!appliedRule || (Number(appliedRule.adjustmentValue || 0) === 0 && (appliedRule.operator || '+') === '+')) {
                        return React.createElement('span', { style: { color: 'var(--text-secondary)', fontSize: '0.75rem' } }, 'Standard (Base)');
                      }
                      const rawOp = appliedRule.operator || '+';
                      const opSymbol = rawOp === '*' ? '×' : (rawOp === '/' ? '÷' : (rawOp === '-' ? '−' : '+'));
                      const valStr = appliedRule.adjustmentValue != null ? appliedRule.adjustmentValue : '0';
                      const typeSymbol = appliedRule.adjustmentType === 'FIXED' ? '₹' : '%';
                      const ruleBadgeText = `Base Price ${opSymbol} ${valStr} ${typeSymbol}`;

                      return React.createElement('div', { style: { display: 'flex', flexDirection: 'column', alignItems: 'center', gap: 2 } },
                        React.createElement('span', {
                          className: 'badge',
                          style: {
                            fontSize: '0.72rem', fontWeight: 700,
                            background: diff > 0 ? 'rgba(16, 185, 129, 0.1)' : (diff < 0 ? 'rgba(239, 68, 68, 0.1)' : 'rgba(99, 102, 241, 0.1)'),
                            color: diff > 0 ? '#10b981' : (diff < 0 ? '#ef4444' : '#6366f1')
                          }
                        }, ruleBadgeText),
                        diff !== 0 && React.createElement('span', { style: { fontSize: '0.68rem', color: 'var(--text-secondary)' } },
                          `${diff > 0 ? '+' : ''}${fmtCurrency(diff)} (${base > 0 ? ((diff / base) * 100).toFixed(1) : 0}%)`
                        )
                      );
                    })()
                  ),
                  React.createElement('td', { style: { textAlign: 'right', fontWeight: 800, fontSize: '0.9rem', color: '#4f46e5' } },
                    fmtCurrency(effective)
                  )
                );
              })
            )
          )
        ),
        React.createElement('div', { className: 'firm-docked-pagination' },
          React.createElement(PaginationControls, {
            currentPage: safeSimPage,
            totalPages: simTotalPages,
            totalItems: products.length,
            pageSize: simPageSize,
            compact: true,
            onPageChange: setSimPage
          })
        )
      ),

      // Profile Modal (Create / Edit)
      showProfileModal && React.createElement('div', {
        className: 'modal-backdrop',
        ref: profileModalRef,
        style: {
          position: 'fixed', top: 0, left: 0, right: 0, bottom: 0,
          background: 'rgba(15, 23, 42, 0.65)', backdropFilter: 'blur(4px)',
          display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 1200, padding: 16
        },
        onClick: (e) => { if (e.target === e.currentTarget) setShowProfileModal(false); },
        onKeyDown: (e) => {
          if (e.key === 'Escape') {
            e.preventDefault();
            setShowProfileModal(false);
          } else if ((e.ctrlKey || e.metaKey) && e.key === 'Enter') {
            e.preventDefault();
            handleSaveProfile();
          }
        }
      },
        React.createElement('div', {
          className: 'card',
          style: {
            width: 480, maxWidth: '95vw', padding: 24, borderRadius: 12,
            background: 'var(--bg-card)', boxShadow: '0 20px 25px -5px rgba(0, 0, 0, 0.3)'
          }
        },
          React.createElement('h3', { style: { margin: 0, marginBottom: 16, fontSize: '1.15rem', fontWeight: 700 } },
            editProfile ? '✏️ Edit Pricing Profile' : '➕ Create Pricing Profile'
          ),
          React.createElement('div', { style: { display: 'flex', flexDirection: 'column', gap: 14 } },
            React.createElement('div', null,
              React.createElement('label', { style: { fontSize: '0.78rem', fontWeight: 600, display: 'block', marginBottom: 4 } }, 'Profile Name *'),
              React.createElement('input', {
                type: 'text',
                autoFocus: true,
                placeholder: 'e.g. Wholesale Tier 1, VIP Corporate',
                className: 'form-control',
                value: profileForm.name,
                onChange: (e) => setProfileForm({ ...profileForm, name: e.target.value }),
                onFocus: (e) => { if (e.target && e.target.select) e.target.select(); },
                onKeyDown: (e) => {
                  if (e.key === 'Enter') {
                    e.preventDefault();
                    const next = profileModalRef.current && profileModalRef.current.querySelector('input[name="profileCode"]');
                    if (next) next.focus();
                  }
                }
              })
            ),
            React.createElement('div', null,
              React.createElement('label', { style: { fontSize: '0.78rem', fontWeight: 600, display: 'block', marginBottom: 4 } }, 'Profile Code'),
              React.createElement('input', {
                type: 'text',
                name: 'profileCode',
                placeholder: 'WHOLESALE_1 (Auto-generated if blank)',
                className: 'form-control',
                value: profileForm.code,
                onChange: (e) => setProfileForm({ ...profileForm, code: e.target.value }),
                onFocus: (e) => { if (e.target && e.target.select) e.target.select(); },
                onKeyDown: (e) => {
                  if (e.key === 'Enter') {
                    e.preventDefault();
                    const next = profileModalRef.current && profileModalRef.current.querySelector('textarea');
                    if (next) next.focus();
                  }
                }
              })
            ),
            React.createElement('div', null,
              React.createElement('label', { style: { fontSize: '0.78rem', fontWeight: 600, display: 'block', marginBottom: 4 } }, 'Description'),
              React.createElement('textarea', {
                rows: 2,
                placeholder: 'Optional notes or description of this tier',
                className: 'form-control',
                value: profileForm.description,
                onChange: (e) => setProfileForm({ ...profileForm, description: e.target.value }),
                onKeyDown: (e) => {
                  if ((e.ctrlKey || e.metaKey) && e.key === 'Enter') {
                    e.preventDefault();
                    handleSaveProfile();
                  }
                }
              })
            ),
            React.createElement('div', { style: { display: 'flex', gap: 20, marginTop: 4 } },
              React.createElement('label', { style: { display: 'flex', alignItems: 'center', gap: 6, fontSize: '0.82rem', cursor: 'pointer' } },
                React.createElement('input', {
                  type: 'checkbox',
                  checked: profileForm.isDefault,
                  onChange: (e) => setProfileForm({ ...profileForm, isDefault: e.target.checked })
                }),
                'Set as Default Profile'
              ),
              React.createElement('label', { style: { display: 'flex', alignItems: 'center', gap: 6, fontSize: '0.82rem', cursor: 'pointer' } },
                React.createElement('input', {
                  type: 'checkbox',
                  checked: profileForm.isActive,
                  onChange: (e) => setProfileForm({ ...profileForm, isActive: e.target.checked })
                }),
                'Active'
              )
            )
          ),
          React.createElement('div', { style: { display: 'flex', justifyContent: 'flex-end', gap: 10, marginTop: 20 } },
            React.createElement('button', { className: 'btn btn-ghost', onClick: () => setShowProfileModal(false) }, 'Cancel'),
            React.createElement('button', { className: 'btn btn-primary', onClick: handleSaveProfile }, 'Save Profile')
          )
        )
      )
    );
  }

  // ═══════════════════════════════════════════════════════════════════
  // 8. PRODUCT INTELLIGENCE HUB (Catalog, Master Maintenance, Pricing, Restock Queue)
  // ═══════════════════════════════════════════════════════════════════
  function ProductIntelligenceHub() {
    const [hubTab, setHubTab] = useState('INTELLIGENCE'); // 'INTELLIGENCE' | 'PRICING' | 'SMART_REORDER'
    const [hubSyncing, setHubSyncing] = useState(false);
    const [hubSyncLabel, setHubSyncLabel] = useState('');
    const [showBulkAddModal, setShowBulkAddModal] = useState(false);
    const [showBulkEditModal, setShowBulkEditModal] = useState(false);
    const [bulkEditInitialProdId, setBulkEditInitialProdId] = useState(null);

    const [products, setProducts] = useState([]);
    const [parties, setParties] = useState([]);
    const [loading, setLoading] = useState(true);
    const [syncing, setSyncing] = useState(false);
    const [searchQuery, setSearchQuery] = useState('');
    const [selectedCategory, setSelectedCategory] = useState('ALL');
    const [itemTypeFilter, setItemTypeFilter] = useState('ALL');
    const [inventoryFilter, setInventoryFilter] = useState('ALL'); // 'ALL' | 'IN_INVENTORY' | 'NOT_IN_INVENTORY'
    const statusFilter = inventoryFilter;
    const setStatusFilter = setInventoryFilter;
    const [needsSetupOnly, setNeedsSetupOnly] = useState(false);
    const [selectedProductId, setSelectedProductId] = useState(null);

    // Product Master Pagination State
    const [masterPage, setMasterPage] = useState(1);
    const [masterPageSize, setMasterPageSize] = useState(8);

    const bulkTableRef = React.useRef(null);

    const loadProducts = useCallback(() => {
      setLoading(true);
      Promise.all([
        API.products.list({ all: true }).catch(() => []),
        API.parties ? API.parties.list().catch(() => []) : Promise.resolve([])
      ]).then(([prods, partyList]) => {
        setProducts(prods || []);
        setParties(partyList || []);
        setLoading(false);
      }).catch(err => {
        console.error('Failed to load products or parties:', err);
        setLoading(false);
      });
    }, []);

    useEffect(() => {
      loadProducts();
    }, [loadProducts]);

    useEffect(() => {
      const handleSyncState = (e) => {
        if (e && e.detail) {
          const activeFid = typeof API !== 'undefined' ? API.firmId : null;
          if (!e.detail.firmId || String(e.detail.firmId) === String(activeFid)) {
            setSyncing(Boolean(e.detail.isSyncing));
          }
        }
      };
      const handleForecastSynced = () => {
        try { loadProducts(); } catch (e) { }
      };
      window.addEventListener('billsoft:forecast-sync-state', handleSyncState);
      window.addEventListener('billsoft:forecast-synced', handleForecastSynced);
      return () => {
        window.removeEventListener('billsoft:forecast-sync-state', handleSyncState);
        window.removeEventListener('billsoft:forecast-synced', handleForecastSynced);
      };
    }, [loadProducts]);

    const handleSync = async () => {
      if (syncing) return;
      setSyncing(true);
      try {
        const activeFid = typeof API !== 'undefined' ? API.firmId : null;
        if (typeof window !== 'undefined' && window.ForecastSyncService) {
          await window.ForecastSyncService.triggerSync(activeFid, { isAutomatic: false });
        } else {
          const res = await API.forecast.adminSync(activeFid);
          if (typeof showToast === 'function') {
            showToast(`Forecast sync complete: ${res.forecastsGenerated || 0} models computed.`, 'success');
          }
        }
        loadProducts();
      } catch (err) {
        console.error(err);
        if (typeof showToast === 'function') showToast('Failed to trigger forecast sync: ' + (err.message || 'Network error'), 'error');
      } finally {
        setSyncing(false);
      }
    };

    const handleUseRecommendation = (prodId, suggestedQty) => {
      setSelectedProductId(null);
      window.__billsoftPendingNav = {
        page: 'firm',
        tab: 'inventory',
        inventoryTab: 'ORDER_PRODUCTS',
        prefillPoItem: {
          productId: prodId,
          suggestedQty: suggestedQty
        },
        ts: Date.now()
      };
      window.dispatchEvent(new CustomEvent('billsoft:navigate', {
        detail: {
          page: 'firm',
          tab: 'inventory',
          inventoryTab: 'ORDER_PRODUCTS'
        }
      }));
      window.dispatchEvent(new CustomEvent('billsoft:add-order-item', {
        detail: {
          productId: prodId,
          quantity: suggestedQty
        }
      }));
    };

    const categories = useMemo(() => {
      const set = new Set();
      products.forEach(p => { if (p.category && p.category.trim()) set.add(p.category.trim()); });
      return Array.from(set).sort();
    }, [products]);

    const partyMap = useMemo(() => {
      const map = {};
      parties.forEach(pt => { map[pt.id] = pt.name || `Vendor #${pt.id}`; });
      return map;
    }, [parties]);

    const isNeedsSetup = (p) => {
      const noCat = !p.category || p.category.trim() === '' || p.category.trim().toUpperCase() === 'UNCATEGORIZED';
      const noCost = p.costPrice == null || Number(p.costPrice) <= 0;
      return noCat || noCost;
    };

    const needsSetupCount = useMemo(() => {
      return products.filter(isNeedsSetup).length;
    }, [products]);

    const filteredProducts = useMemo(() => {
      return products.filter(p => {
        if (searchQuery) {
          const q = searchQuery.toLowerCase().trim();
          const matchName = p.name && p.name.toLowerCase().includes(q);
          const matchHsn = p.hsnCode && p.hsnCode.toLowerCase().includes(q);
          const matchSku = p.sku && p.sku.toLowerCase().includes(q);
          const matchBarcode = p.barcode && p.barcode.toLowerCase().includes(q);
          if (!matchName && !matchHsn && !matchSku && !matchBarcode) return false;
        }
        if (selectedCategory === 'UNCATEGORIZED') {
          if (p.category && p.category.trim() !== '' && p.category.trim().toUpperCase() !== 'UNCATEGORIZED') {
            return false;
          }
        } else if (selectedCategory !== 'ALL') {
          if ((p.category || '').trim() !== selectedCategory) return false;
        }
        if (itemTypeFilter !== 'ALL' && (p.itemType || 'GOODS') !== itemTypeFilter) return false;
        if (inventoryFilter === 'IN_INVENTORY' && !p.inInventory) return false;
        if (inventoryFilter === 'NOT_IN_INVENTORY' && p.inInventory) return false;
        if (needsSetupOnly && !isNeedsSetup(p)) return false;
        return true;
      });
    }, [products, searchQuery, selectedCategory, itemTypeFilter, inventoryFilter, needsSetupOnly]);

    useEffect(() => {
      setMasterPage(1);
    }, [searchQuery, selectedCategory, itemTypeFilter, inventoryFilter, needsSetupOnly]);

    const totalMasterPages = Math.max(1, Math.ceil(filteredProducts.length / masterPageSize));
    const safeMasterPage = Math.min(masterPage, totalMasterPages);
    const paginatedMasterProducts = useMemo(() => {
      const start = (safeMasterPage - 1) * masterPageSize;
      return filteredProducts.slice(start, start + masterPageSize);
    }, [filteredProducts, safeMasterPage, masterPageSize]);

    const displayedProducts = paginatedMasterProducts;

    const catalogSummary = useMemo(() => {
      let totalStock = 0;
      let lowStockCount = 0;
      let serviceCount = 0;
      let untrackedCount = 0;
      products.forEach(p => {
        if ((p.itemType || 'GOODS') === 'SERVICE') {
          serviceCount++;
        } else if (!p.inInventory) {
          untrackedCount++;
        } else {
          const stock = Number(p.stockQuantity || 0);
          totalStock += stock;
          const minLvl = Number(p.minStockLevel || 5);
          if (stock <= minLvl) lowStockCount++;
        }
      });
      return {
        totalProducts: products.length,
        totalStockUnits: totalStock,
        lowStockAlerts: lowStockCount,
        serviceItems: serviceCount,
        untrackedItems: untrackedCount
      };
    }, [products]);

    const handleTabChange = (newTab) => {
      setHubTab(newTab);
    };

    return React.createElement('div', { className: 'forecast-hub-container rcrm-pi-workspace', style: { display: 'flex', flexDirection: 'column', gap: 8 } },
      // Category Datalist for autocomplete
      React.createElement('datalist', { id: 'master-categories-datalist' },
        categories.map(c => React.createElement('option', { key: c, value: c }))
      ),

      // Top Navigation Tabs (Unified with Inventory rcrm-subtabs-track)
      React.createElement('div', { className: 'rcrm-subtabs-track', style: { marginBottom: 4 } },
        React.createElement('button', {
          type: 'button',
          className: `btn rcrm-subtab-item ${hubTab === 'INTELLIGENCE' ? 'active' : ''}`,
          onClick: () => handleTabChange('INTELLIGENCE')
        }, 'Catalog & Product Master'),
        React.createElement('button', {
          type: 'button',
          className: `btn rcrm-subtab-item ${hubTab === 'PRICING' ? 'active' : ''}`,
          onClick: () => handleTabChange('PRICING')
        }, 'Pricing Profiles & Matrix')
      ),

      // Unified Page Header & Action Bar (Matches Inventory header hierarchy)
      React.createElement('div', { className: 'manager-header rcrm-view-header rcrm-pi-header' },
        React.createElement('div', { className: 'rcrm-view-header-title', style: { minWidth: 200 } },
          React.createElement('h2', { className: 'card-title' },
            'Products & Catalog Master'
          ),
          React.createElement('p', { className: 'rcrm-view-header-desc' },
            'Manage product catalog, commercial pricing, tax profiles, and vendor defaults.'
          )
        ),
        React.createElement('div', { className: 'rcrm-action-cluster', style: { display: 'flex', alignItems: 'center', gap: 6, flexWrap: 'wrap' } },
          React.createElement('button', {
            id: 'btn-nav-order-products',
            className: 'btn btn-outline btn-sm',
            onClick: () => {
              window.dispatchEvent(new CustomEvent('billsoft:navigate-subtab', {
                detail: { page: 'firm', tab: 'inventory', inventoryTab: 'ORDER_PRODUCTS' }
              }));
              window.dispatchEvent(new CustomEvent('billsoft:navigate', {
                detail: { page: 'firm', tab: 'inventory', inventoryTab: 'ORDER_PRODUCTS' }
              }));
            },
            style: { display: 'inline-flex', alignItems: 'center', gap: 4, fontWeight: 500, fontSize: '0.78rem', padding: '4px 8px' }
          }, 'Order Products'),

          React.createElement('button', {
            className: 'btn btn-outline btn-sm',
            onClick: () => setShowBulkAddModal(true),
            style: { display: 'inline-flex', alignItems: 'center', gap: 4, fontWeight: 500, fontSize: '0.78rem', padding: '4px 8px' }
          }, '+ Bulk Add Products'),

          React.createElement('button', {
            className: 'btn btn-outline btn-sm',
            onClick: async () => {
              try {
                const csvData = await API.products.exportCsv();
                const blob = new Blob([csvData], { type: 'text/csv;charset=utf-8;' });
                const url = URL.createObjectURL(blob);
                const a = document.createElement('a');
                a.href = url;
                a.download = `products_export_${BillsoftUtils.todayStr ? BillsoftUtils.todayStr() : new Date().toLocaleDateString('en-CA')}.csv`;
                document.body.appendChild(a);
                a.click();
                document.body.removeChild(a);
                URL.revokeObjectURL(url);
                if (typeof showToast === 'function') showToast('Products exported to CSV successfully', 'success');
              } catch (err) {
                if (typeof showToast === 'function') showToast('Failed to export CSV: ' + err.message, 'error');
              }
            },
            style: { display: 'inline-flex', alignItems: 'center', gap: 4, fontWeight: 500, fontSize: '0.78rem', padding: '4px 8px' }
          }, 'Export CSV'),

          hubTab === 'INTELLIGENCE' && React.createElement('button', {
            id: 'btn-force-refresh-forecasts-hub',
            className: 'btn btn-outline btn-sm',
            disabled: hubSyncing,
            onClick: async () => {
              if (hubSyncing) return;
              setHubSyncing(true);
              setHubSyncLabel('Syncing...');
              try {
                if (typeof window !== 'undefined' && window.ForecastSyncService && window.ForecastSyncService.triggerSync) {
                  await window.ForecastSyncService.triggerSync(true);
                } else {
                  await API.request('/forecast/admin/sync?force=true', { method: 'POST' });
                }
                const st = await API.request('/forecast/admin/sync/status').catch(() => null);
                if (st && st.isFresh === false && st.error) {
                  setHubSyncLabel('Sync failed');
                  if (typeof showToast === 'function') showToast(st.error, 'error');
                } else {
                  setHubSyncLabel('Forecasts updated');
                  if (typeof loadData === 'function') loadData();
                  if (typeof showToast === 'function') showToast('Forecasts refreshed successfully', 'success');
                }
              } catch (err) {
                setHubSyncLabel('Sync failed');
                if (typeof showToast === 'function') showToast('Forecast refresh failed: ' + (err.message || 'Error'), 'error');
              } finally {
                setHubSyncing(false);
              }
            },
            style: { display: 'inline-flex', alignItems: 'center', gap: 4, fontWeight: 600, fontSize: '0.78rem', padding: '4px 10px' }
          }, hubSyncing ? 'Syncing Forecasts...' : (hubSyncLabel || 'Force Refresh Forecasts')),

          hubTab === 'INTELLIGENCE' && React.createElement('button', {
            id: 'btn-product-master-bulk-edit',
            className: 'btn btn-primary btn-sm',
            onClick: () => {
              setBulkEditInitialProdId(null);
              setShowBulkEditModal(true);
            },
            style: { display: 'inline-flex', alignItems: 'center', gap: 4, fontWeight: 600, fontSize: '0.78rem', padding: '4px 10px' }
          }, 'Bulk Edit Mode')
        )
      ),

      // TAB 1: PRICING PROFILES & MATRIX
      hubTab === 'PRICING' && React.createElement(PricingProfileManager, null),

      // TAB 2: SMART REORDER
      hubTab === 'SMART_REORDER' && React.createElement(SmartReorderView, {
        onOpenInsights: (prodId) => setSelectedProductId(prodId),
        onPrefillPo: handleUseRecommendation
      }),

      // TAB 3: PRODUCT MASTER & INTELLIGENCE
      hubTab === 'INTELLIGENCE' && React.createElement(React.Fragment, null,
        // Top KPI Ribbon (Restrained emerald & neutral tokens matching Inventory)
        React.createElement('div', { className: 'firm-kpi-ribbon', style: { display: 'flex', alignItems: 'center', flexWrap: 'wrap', gap: 6, marginBottom: 4, padding: '4px 10px', fontSize: '0.78rem' } },
          React.createElement('div', { className: 'firm-kpi-ribbon-item', style: { padding: '2px 8px' } },
            React.createElement('span', { className: 'label', style: { color: 'var(--rcrm-pi-text-muted)', fontWeight: 500 } }, 'Active Products:'),
            React.createElement('span', { className: 'value firm-kpi-ribbon-val', style: { fontVariantNumeric: 'tabular-nums', fontWeight: 700 } }, catalogSummary.totalProducts),
            React.createElement('span', { className: 'subtext', style: { fontSize: '0.70rem', color: 'var(--rcrm-pi-text-muted)' } }, `(${catalogSummary.untrackedItems || 0} catalog, ${Math.max(0, catalogSummary.totalProducts - (catalogSummary.untrackedItems || 0))} tracked)`)
          ),
          React.createElement('div', { className: 'firm-kpi-ribbon-item', style: { padding: '2px 8px' } },
            React.createElement('span', { className: 'label', style: { color: 'var(--rcrm-pi-text-muted)', fontWeight: 500 } }, 'Total Stock:'),
            React.createElement('span', { className: 'value firm-kpi-ribbon-val', style: { color: 'var(--rcrm-sem-green-fg)', fontVariantNumeric: 'tabular-nums', fontWeight: 700 } }, fmtNum(catalogSummary.totalStockUnits, 0)),
            React.createElement('span', { className: 'subtext', style: { fontSize: '0.70rem', color: 'var(--rcrm-pi-text-muted)' } }, 'units')
          ),
          React.createElement('div', {
            className: 'firm-kpi-ribbon-item clickable',
            style: { cursor: 'pointer', padding: '2px 8px' },
            onClick: () => {
              setInventoryFilter(inventoryFilter === 'IN_INVENTORY' ? 'ALL' : 'IN_INVENTORY');
            }
          },
            React.createElement('span', { className: 'label', style: { color: catalogSummary.lowStockAlerts > 0 ? 'var(--rcrm-sem-amber-fg)' : 'var(--rcrm-pi-text-muted)', fontWeight: 500 } }, 'Low Stock Alerts:'),
            React.createElement('span', { className: 'value firm-kpi-ribbon-val', style: { color: catalogSummary.lowStockAlerts > 0 ? 'var(--rcrm-sem-amber-fg)' : 'var(--rcrm-pi-text)', fontVariantNumeric: 'tabular-nums', fontWeight: 700 } }, catalogSummary.lowStockAlerts)
          ),
          React.createElement('div', {
            className: `firm-kpi-ribbon-item clickable ${needsSetupOnly ? 'active-filter' : ''}`,
            style: { cursor: 'pointer', padding: '2px 8px' },
            onClick: () => setNeedsSetupOnly(!needsSetupOnly)
          },
            React.createElement('span', { className: 'label', style: { color: needsSetupCount > 0 ? 'var(--rcrm-sem-blue-fg)' : 'var(--rcrm-pi-text-muted)', fontWeight: 500 } }, 'Needs Master Setup:'),
            React.createElement('span', { className: 'value firm-kpi-ribbon-val', style: { color: needsSetupCount > 0 ? 'var(--rcrm-sem-blue-fg)' : 'var(--rcrm-pi-text)', fontVariantNumeric: 'tabular-nums', fontWeight: 700 } }, needsSetupCount),
            needsSetupOnly && React.createElement('span', { className: 'subtext', style: { fontSize: '0.70rem', color: 'var(--rcrm-pi-emerald-dark)' } }, '(filtered)')
          )
        ),

        // Filter & Action Toolbar (Unified with Inventory search/filter card)
        React.createElement('div', {
          className: 'card rcrm-pi-filter-card'
        },
          React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap', flex: 1 } },
            React.createElement('div', { style: { position: 'relative', width: 220, minWidth: 180 } },
              React.createElement('input', {
                type: 'text',
                placeholder: 'Search name, HSN/SAC, barcode...',
                className: 'input input-sm w-full',
                style: { paddingLeft: 10, paddingRight: 24, height: 30, fontSize: '0.80rem' },
                value: searchQuery,
                onChange: (e) => setSearchQuery(e.target.value)
              }),
              searchQuery && React.createElement('button', {
                type: 'button',
                style: { position: 'absolute', right: 6, top: '50%', transform: 'translateY(-50%)', background: 'none', border: 'none', cursor: 'pointer', opacity: 0.6, fontSize: '0.75rem' },
                onClick: () => setSearchQuery('')
              }, '✕')
            ),
            React.createElement('select', {
              className: 'select select-sm',
              style: { width: 170, minWidth: 140, height: 30, padding: '2px 28px 2px 8px', fontSize: '0.80rem' },
              value: selectedCategory,
              onChange: (e) => setSelectedCategory(e.target.value)
            },
              React.createElement('option', { value: 'ALL' }, 'All Categories'),
              React.createElement('option', { value: 'UNCATEGORIZED' }, 'Uncategorized'),
              categories.map(c => React.createElement('option', { key: c, value: c }, c))
            ),
            React.createElement('select', {
              className: 'select select-sm',
              style: { width: 150, minWidth: 130, height: 30, padding: '2px 28px 2px 8px', fontSize: '0.80rem' },
              value: inventoryFilter,
              onChange: (e) => setInventoryFilter(e.target.value)
            },
              React.createElement('option', { value: 'ALL' }, 'All Status'),
              React.createElement('option', { value: 'IN_INVENTORY' }, 'In Inventory'),
              React.createElement('option', { value: 'NOT_IN_INVENTORY' }, 'Catalog Only')
            ),
            React.createElement('button', {
              type: 'button',
              className: `btn ${needsSetupOnly ? 'btn-primary' : 'btn-outline'} btn-sm`,
              onClick: () => setNeedsSetupOnly(!needsSetupOnly),
              style: { display: 'inline-flex', alignItems: 'center', gap: 4, height: 30, fontSize: '0.78rem' }
            }, `Needs Setup (${needsSetupCount})`)
          ),
          React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 8 } },
            React.createElement('span', { style: { fontSize: '0.78rem', color: 'var(--rcrm-pi-text-muted)', whiteSpace: 'nowrap' } },
              `Showing ${paginatedMasterProducts.length} of ${filteredProducts.length} products`
            )
          )
        ),

        // Product Master Table
        React.createElement('div', {
          ref: bulkTableRef,
          tabIndex: 0,
          onKeyDown: (e) => {
            if (e.target && (['INPUT', 'TEXTAREA', 'SELECT'].includes(e.target.tagName) || e.target.isContentEditable)) return;
            const el = e.currentTarget;
            if (!el) return;
            const scrollStep = 55;
            const pageStep = el.clientHeight ? el.clientHeight * 0.8 : 300;
            if (e.key === 'ArrowDown') { e.preventDefault(); el.scrollBy({ top: scrollStep, behavior: 'smooth' }); }
            else if (e.key === 'ArrowUp') { e.preventDefault(); el.scrollBy({ top: -scrollStep, behavior: 'smooth' }); }
            else if (e.key === 'PageDown') { e.preventDefault(); el.scrollBy({ top: pageStep, behavior: 'smooth' }); }
            else if (e.key === 'PageUp') { e.preventDefault(); el.scrollBy({ top: -pageStep, behavior: 'smooth' }); }
            else if (e.key === 'Home') { e.preventDefault(); el.scrollTo({ top: 0, behavior: 'smooth' }); }
            else if (e.key === 'End') { e.preventDefault(); el.scrollTo({ top: el.scrollHeight, behavior: 'smooth' }); }
          },
          className: 'table-container card firm-table-card',
          style: { padding: 0, overflowX: 'auto', overflowY: 'auto', maxHeight: 'calc(100vh - 270px)', flex: 1, minHeight: 0, outline: 'none', position: 'relative' }
        },
          React.createElement('table', {
            className: 'data-table',
            style: { width: '100%', margin: 0, borderCollapse: 'collapse', minWidth: '100%' }
          },
            React.createElement('thead', { style: { position: 'sticky', top: 0, background: 'var(--rcrm-pi-surface-alt)', zIndex: 12 } },
              React.createElement('tr', null,
                React.createElement('th', {
                  style: {
                    width: '24%',
                    position: 'sticky',
                    left: 0,
                    zIndex: 20,
                    background: 'var(--rcrm-pi-surface-alt)',
                    boxShadow: '2px 0 6px -1px rgba(0,0,0,0.25)'
                  }
                }, 'Product Name'),
                React.createElement('th', { style: { width: '12%' } }, 'HSN/SAC'),
                React.createElement('th', { style: { width: '12%' } }, 'Category'),
                React.createElement('th', { style: { width: '16%', textAlign: 'right' } }, 'Commercials'),
                React.createElement('th', { style: { width: '13%' } }, 'Stock Status'),
                React.createElement('th', { style: { width: '13%' } }, 'Tax & Vendor'),
                React.createElement('th', { style: { width: '10%', textAlign: 'center' } }, 'Actions')
              )
            ),
            React.createElement('tbody', null,
              loading ? React.createElement('tr', null,
                React.createElement('td', { colSpan: 7, style: { textAlign: 'center', padding: 30, color: 'var(--text-secondary)' } },
                  'Loading product master records...'
                )
              ) : displayedProducts.length === 0 ? React.createElement('tr', null,
                React.createElement('td', { colSpan: 7, style: { textAlign: 'center', padding: 30, color: 'var(--text-secondary)' } },
                  'No products match the selected criteria.'
                )
              ) : displayedProducts.map((p) => {
                const isService = (p.itemType || 'GOODS') === 'SERVICE';
                const isTracked = Boolean(p.inInventory);
                const stock = Number(p.stockQuantity || 0);
                const minLvl = Number(p.minStockLevel || 5);
                const marginPct = (p.price && p.costPrice && p.price > 0)
                  ? Math.round(((p.price - p.costPrice) / p.price) * 100)
                  : null;
                return React.createElement('tr', {
                  key: p.id,
                  style: { cursor: 'pointer' },
                  onClick: () => setSelectedProductId(p.id)
                },
                  // 1. Product Name
                  React.createElement('td', null,
                    React.createElement('div', { style: { fontWeight: 600, color: 'var(--text-primary)', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis', maxWidth: 220 } }, p.name),
                    React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 6, marginTop: 2, flexWrap: 'wrap' } },
                      p.barcode && React.createElement('span', { style: { fontFamily: 'monospace', fontSize: '0.72rem', color: 'var(--text-secondary)' } },
                        `🏷️ ${p.barcode}`
                      ),
                      isNeedsSetup(p) && React.createElement('span', {
                        className: 'rcrm-pi-badge rcrm-pi-badge-amber',
                        style: { fontSize: '0.65rem', padding: '1px 5px' }
                      }, 'Setup')
                    )
                  ),
                  // 2. HSN/SAC
                  React.createElement('td', null,
                    p.hsnCode ? React.createElement('span', { className: 'rcrm-pi-badge rcrm-pi-badge-neutral', style: { fontFamily: 'monospace', fontSize: '0.73rem', padding: '2px 6px' } }, p.hsnCode) : React.createElement('span', { style: { color: 'var(--text-muted)' } }, '—')
                  ),
                  // 3. Category
                  React.createElement('td', null,
                    React.createElement('span', {
                      style: {
                        fontSize: '0.8rem',
                        fontWeight: p.category && p.category !== 'UNCATEGORIZED' ? 500 : 400,
                        color: (!p.category || p.category === 'UNCATEGORIZED') ? 'var(--rcrm-sem-amber-fg)' : 'var(--rcrm-pi-text)'
                      }
                    }, p.category || 'UNCATEGORIZED')
                  ),
                  // 4. Commercials (Base Price + Cost Price + Margin)
                  React.createElement('td', { style: { textAlign: 'right' } },
                    React.createElement('div', { style: { fontWeight: 700, color: 'var(--rcrm-pi-text)', fontSize: '0.88rem', fontVariantNumeric: 'tabular-nums' } },
                      fmtCurrency(p.price)
                    ),
                    React.createElement('div', { style: { fontSize: '0.75rem', color: 'var(--rcrm-pi-text-muted)', marginTop: 2 } },
                      p.costPrice ? `${fmtCurrency(p.costPrice)}${marginPct != null ? ` (${marginPct}% mrg)` : ''}` : 'Cost: —'
                    )
                  ),
                  // 5. Stock Status
                  React.createElement('td', null,
                    isService ? React.createElement('span', {
                      className: 'rcrm-pi-badge rcrm-pi-badge-blue',
                      style: { fontSize: '0.7rem' }
                    }, 'SERVICE')
                      : !isTracked ? React.createElement('span', {
                        className: 'rcrm-pi-badge rcrm-pi-badge-neutral',
                        style: { fontSize: '0.7rem' }
                      }, 'Catalog Only')
                        : React.createElement('div', null,
                          React.createElement('span', {
                            className: `rcrm-pi-badge ${stock <= 0 ? 'rcrm-pi-badge-red' : (stock <= minLvl ? 'rcrm-pi-badge-amber' : 'rcrm-pi-badge-green')}`,
                            style: { fontWeight: 700, fontSize: '0.75rem' }
                          }, `${fmtNum(stock, 0)} ${p.unit || 'pcs'}`),
                          React.createElement('div', { style: { fontSize: '0.70rem', color: 'var(--rcrm-pi-text-muted)', marginTop: 2 } },
                            `Min: ${fmtNum(minLvl, 0)}`
                          )
                        )
                  ),
                  // 6. Tax & Vendor
                  React.createElement('td', null,
                    React.createElement('div', { style: { fontSize: '0.78rem', color: 'var(--rcrm-pi-text)' } },
                      `${p.gstPercentage != null ? p.gstPercentage + '%' : '0%'} GST${p.hsnCode ? ` · ${p.hsnCode}` : ''}`
                    ),
                    React.createElement('div', { style: { fontSize: '0.72rem', color: 'var(--rcrm-pi-text-muted)', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis', maxWidth: 130, marginTop: 1 } },
                      p.preferredPartyId ? (partyMap[p.preferredPartyId] || `Vendor #${p.preferredPartyId}`) : 'No vendor'
                    )
                  ),
                  // 7. Actions
                  React.createElement('td', { style: { textAlign: 'center' } },
                    React.createElement('div', {
                      style: { display: 'inline-flex', gap: 4, alignItems: 'center' },
                      onClick: (e) => e.stopPropagation()
                    },
                      React.createElement('button', {
                        className: 'btn btn-outline btn-xs',
                        style: { padding: '2px 7px', fontSize: '0.74rem' },
                        title: 'Edit product',
                        onClick: () => {
                          setBulkEditInitialProdId(p.id);
                          setShowBulkEditModal(true);
                        }
                      }, 'Edit'),
                      React.createElement('button', {
                        className: 'rcrm-pi-icon-btn primary',
                        title: 'View Insights',
                        onClick: () => setSelectedProductId(p.id)
                      }, '📊'),
                      !isService && isTracked && React.createElement('button', {
                        className: 'rcrm-pi-icon-btn primary',
                        title: 'Quick Reorder',
                        onClick: () => handleUseRecommendation(p.id, 10)
                      }, '🛒')
                    )
                  )
                );
              })
            )
          )
        ),

        // Docked pagination footer
        React.createElement('div', { className: 'firm-docked-pagination' },
          React.createElement('div', null,
            `Showing ${filteredProducts.length === 0 ? 0 : (safeMasterPage - 1) * masterPageSize + 1}–${Math.min(safeMasterPage * masterPageSize, filteredProducts.length)} of ${filteredProducts.length} products`
          ),
          React.createElement('div', { style: { display: 'flex', alignItems: 'center', gap: 8 } },
            React.createElement('span', { style: { fontSize: '0.78rem', color: 'var(--text-secondary)' } }, 'Rows:'),
            React.createElement('select', {
              className: 'form-control form-control-sm',
              style: { width: 'auto', padding: '2px 6px', height: 26, fontSize: '0.78rem' },
              value: masterPageSize,
              onChange: (e) => {
                setMasterPageSize(Number(e.target.value));
                setMasterPage(1);
              }
            },
              React.createElement('option', { value: 8 }, '8'),
              React.createElement('option', { value: 15 }, '15'),
              React.createElement('option', { value: 25 }, '25'),
              React.createElement('option', { value: 50 }, '50')
            ),
            React.createElement('button', {
              className: 'btn btn-outline btn-xs',
              disabled: safeMasterPage <= 1,
              onClick: () => setMasterPage(p => Math.max(1, p - 1))
            }, '◀ Prev'),
            React.createElement('span', { style: { fontSize: '0.8rem', fontWeight: 600 } }, `${safeMasterPage} / ${totalMasterPages}`),
            React.createElement('button', {
              className: 'btn btn-outline btn-xs',
              disabled: safeMasterPage >= totalMasterPages,
              onClick: () => setMasterPage(p => Math.min(totalMasterPages, p + 1))
            }, 'Next ▶')
          )
        )
      ),

      // Detail Drawer Modal
      selectedProductId && React.createElement(ProductDetailDrawer, {
        productId: selectedProductId,
        onClose: () => setSelectedProductId(null),
        onUseRecommendation: handleUseRecommendation,
        onViewSmartReorder: () => {
          setSelectedProductId(null);
          window.dispatchEvent(new CustomEvent('billsoft:navigate', {
            detail: { page: 'firm', tab: 'inventory', inventoryTab: 'ORDER_PRODUCTS' }
          }));
        }
      }),

      // Bulk Add Modal
      showBulkAddModal && React.createElement(BulkProductAddModal, {
        onClose: () => setShowBulkAddModal(false),
        onSuccess: () => loadProducts(),
        existingCategories: categories
      }),

      // Product Master Bulk Edit Modal (Standardized large centered modal)
      showBulkEditModal && React.createElement(ProductMasterBulkEditModal, {
        products: products,
        categories: categories,
        parties: parties,
        initialProductId: bulkEditInitialProdId,
        onClose: () => {
          setShowBulkEditModal(false);
          setBulkEditInitialProdId(null);
        },
        onSuccess: () => {
          setShowBulkEditModal(false);
          setBulkEditInitialProdId(null);
          loadProducts();
        }
      })
    );
  }

  return {
    DemandForecastChart,
    ProductDetailDrawer,
    ProductIntelligenceHub,
    SmartReorderView,
    BulkProductAddModal,
    InventoryBulkEditModal,
    ProductMasterBulkEditModal,
    PricingProfileManager
  };
}));
