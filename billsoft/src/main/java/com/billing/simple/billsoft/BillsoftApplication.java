package com.billing.simple.billsoft;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import org.springframework.context.annotation.Bean;
import org.springframework.web.client.RestTemplate;

@org.springframework.scheduling.annotation.EnableScheduling
@SpringBootApplication
public class BillsoftApplication {

	public static void main(String[] args) {
		String dataDir = com.billing.simple.billsoft.util.DataDirectoryResolver.resolveDataDirectoryPath();
		System.setProperty("BILLSOFT_DATA_DIR", dataDir);
		SpringApplication.run(BillsoftApplication.class, args);
	}

	@Bean
	public RestTemplate restTemplate() {
		org.springframework.http.client.SimpleClientHttpRequestFactory factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(15000);
		factory.setReadTimeout(25000);
		return new RestTemplate(factory);
	}

	@Bean
	public static org.springframework.beans.factory.config.BeanPostProcessor earlyPlannerSchemaMigration() {
		final java.util.Set<Integer> migratedIds = java.util.concurrent.ConcurrentHashMap.newKeySet();
		return new org.springframework.beans.factory.config.BeanPostProcessor() {
			@Override
			public Object postProcessAfterInitialization(Object bean, String beanName) {
				if (bean instanceof javax.sql.DataSource ds) {
					if (ds instanceof com.billing.simple.billsoft.demo.DynamicRoutingDataSource routingDs) {
						if (routingDs.getNormalDataSource() != null && migratedIds.add(System.identityHashCode(routingDs.getNormalDataSource()))) {
							migrateSingleDataSource(routingDs.getNormalDataSource());
						}
						if (routingDs.getDemoDataSource() != null && migratedIds.add(System.identityHashCode(routingDs.getDemoDataSource()))) {
							migrateSingleDataSource(routingDs.getDemoDataSource());
						}
					} else if (migratedIds.add(System.identityHashCode(ds))) {
						migrateSingleDataSource(ds);
					}
				}
				return bean;
			}
		};
	}

	private static void migrateSingleDataSource(javax.sql.DataSource ds) {
		if (ds == null) return;
		try {
			com.billing.simple.billsoft.security.DatabaseSafetyGuard.assertSafeDataSource(ds);
			try (java.sql.Connection conn = ds.getConnection();
					java.sql.Statement stmt = conn.createStatement()) {
				try {
					stmt.execute("ALTER TABLE reminders ADD COLUMN IF NOT EXISTS archived BOOLEAN DEFAULT FALSE NOT NULL");
					stmt.execute("UPDATE reminders SET archived = FALSE WHERE archived IS NULL");
				} catch (Exception ignored) {}
				try {
					java.util.List<String> checkConstraints = new java.util.ArrayList<>();
					try (java.sql.ResultSet rs = stmt.executeQuery(
							"SELECT CONSTRAINT_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS " +
									"WHERE UPPER(TABLE_NAME) = 'GOALS' AND UPPER(CONSTRAINT_TYPE) = 'CHECK'")) {
						while (rs.next()) {
							checkConstraints.add(rs.getString(1));
						}
					}
					for (String cname : checkConstraints) {
						stmt.execute("ALTER TABLE goals DROP CONSTRAINT \"" + cname.replace("\"", "\"\"") + "\"");
					}
					try {
						stmt.execute("ALTER TABLE goals ALTER COLUMN goal_type VARCHAR(50)");
					} catch (Exception ignored) {}
					stmt.execute("ALTER TABLE goals ADD COLUMN IF NOT EXISTS archived BOOLEAN DEFAULT FALSE NOT NULL");
					stmt.execute("UPDATE goals SET archived = FALSE WHERE archived IS NULL");
					stmt.execute("UPDATE goals SET goal_type = 'GOAL' WHERE goal_type IS NOT NULL AND goal_type NOT IN ('GOAL', 'HABIT', 'QUIT_HABIT')");
				} catch (Exception ex) {
					System.err.println("[EarlyPlannerMigration] goals migration note: " + ex.getMessage());
				}
				try {
					stmt.execute("ALTER TABLE telegram_authorized_users ADD COLUMN IF NOT EXISTS planner_notifications_enabled BOOLEAN DEFAULT FALSE NOT NULL");
					stmt.execute("UPDATE telegram_authorized_users SET planner_notifications_enabled = FALSE WHERE planner_notifications_enabled IS NULL");
				} catch (Exception ignored) {}
			}
		} catch (Exception ex) {
			System.err.println("[EarlyPlannerMigration] datasource check skipped: " + ex.getMessage());
		}
	}

	@Bean
	public org.springframework.boot.CommandLineRunner databaseSchemaMigration(javax.sql.DataSource dataSource) {
		return args -> {
			com.billing.simple.billsoft.security.DatabaseSafetyGuard.assertSafeDataSource(dataSource);
			try (java.sql.Connection conn = dataSource.getConnection();
					java.sql.Statement stmt = conn.createStatement()) {
				try {
					stmt.execute("ALTER TABLE invoices ALTER COLUMN status VARCHAR(50)");
				} catch (Exception ignored) {
				}
				try {
					stmt.execute("ALTER TABLE notes ALTER COLUMN content CLOB");
				} catch (Exception ignored) {
				}
				try {
					stmt.execute("ALTER TABLE notes ALTER COLUMN tags VARCHAR(1000)");
				} catch (Exception ignored) {
				}
				try {
					stmt.execute("ALTER TABLE reminders ADD COLUMN IF NOT EXISTS archived BOOLEAN DEFAULT FALSE NOT NULL");
					stmt.execute("UPDATE reminders SET archived = FALSE WHERE archived IS NULL");
				} catch (Exception ignored) {
				}
				try {
					stmt.execute("ALTER TABLE goals ADD COLUMN IF NOT EXISTS archived BOOLEAN DEFAULT FALSE NOT NULL");
					stmt.execute("UPDATE goals SET archived = FALSE WHERE archived IS NULL");
					stmt.execute("UPDATE goals SET goal_type = 'GOAL' WHERE goal_type IS NOT NULL AND goal_type NOT IN ('GOAL', 'HABIT', 'QUIT_HABIT')");
				} catch (Exception ignored) {
				}
				try {
					stmt.execute("ALTER TABLE telegram_authorized_users ADD COLUMN IF NOT EXISTS planner_notifications_enabled BOOLEAN DEFAULT FALSE NOT NULL");
					stmt.execute("UPDATE telegram_authorized_users SET planner_notifications_enabled = FALSE WHERE planner_notifications_enabled IS NULL");
				} catch (Exception ignored) {
				}
				try {
					stmt.execute(
							"ALTER TABLE purchase_orders ADD COLUMN IF NOT EXISTS hide_prices_on_po BOOLEAN DEFAULT FALSE");
				} catch (Exception ignored) {
				}
				try {
					stmt.execute("ALTER TABLE products ADD COLUMN IF NOT EXISTS preferred_party_id BIGINT");
				} catch (Exception ignored) {
				}
				try {
					stmt.execute(
							"ALTER TABLE products ADD COLUMN IF NOT EXISTS in_inventory BOOLEAN DEFAULT TRUE NOT NULL");
				} catch (Exception ignored) {
				}
				try {
					stmt.execute("UPDATE products SET in_inventory = TRUE WHERE in_inventory IS NULL");
				} catch (Exception ignored) {
				}
				try {
					stmt.execute(
							"ALTER TABLE products ADD COLUMN IF NOT EXISTS is_archived BOOLEAN DEFAULT FALSE NOT NULL");
				} catch (Exception ignored) {
				}
				try {
					stmt.execute("UPDATE products SET is_archived = FALSE WHERE is_archived IS NULL");
				} catch (Exception ignored) {
				}
				try {
					stmt.execute("ALTER TABLE invoice_payments ALTER COLUMN invoice_id DROP NOT NULL");
				} catch (Exception ignored) {
				}
				try {
					stmt.execute("ALTER TABLE invoice_payments ALTER COLUMN invoice_id SET NULL");
				} catch (Exception ignored) {
				}
				try {
					stmt.execute("ALTER TABLE invoices ALTER COLUMN version SET DEFAULT 0");
				} catch (Exception ignored) {
				}
				try {
					stmt.execute("UPDATE invoices SET version = 0 WHERE version IS NULL");
				} catch (Exception ignored) {
				}

				// AUDIT-032 & AUDIT-036: Add GST breakdown and master data snapshot columns
				try {
					stmt.execute("ALTER TABLE invoices ADD COLUMN IF NOT EXISTS place_of_supply VARCHAR(100)");
					stmt.execute(
							"ALTER TABLE invoices ADD COLUMN IF NOT EXISTS cgst_amount DECIMAL(15, 2) DEFAULT 0.00");
					stmt.execute(
							"ALTER TABLE invoices ADD COLUMN IF NOT EXISTS sgst_amount DECIMAL(15, 2) DEFAULT 0.00");
					stmt.execute(
							"ALTER TABLE invoices ADD COLUMN IF NOT EXISTS igst_amount DECIMAL(15, 2) DEFAULT 0.00");

					stmt.execute("ALTER TABLE invoices ADD COLUMN IF NOT EXISTS firm_name_snapshot VARCHAR(255)");
					stmt.execute("ALTER TABLE invoices ADD COLUMN IF NOT EXISTS firm_gstin_snapshot VARCHAR(50)");
					stmt.execute("ALTER TABLE invoices ADD COLUMN IF NOT EXISTS firm_address_snapshot VARCHAR(1000)");
					stmt.execute("ALTER TABLE invoices ADD COLUMN IF NOT EXISTS firm_phone_snapshot VARCHAR(50)");
					stmt.execute("ALTER TABLE invoices ADD COLUMN IF NOT EXISTS firm_email_snapshot VARCHAR(100)");

					stmt.execute("ALTER TABLE invoices ADD COLUMN IF NOT EXISTS customer_name_snapshot VARCHAR(255)");
					stmt.execute("ALTER TABLE invoices ADD COLUMN IF NOT EXISTS customer_gstin_snapshot VARCHAR(50)");
					stmt.execute(
							"ALTER TABLE invoices ADD COLUMN IF NOT EXISTS customer_address_snapshot VARCHAR(1000)");
					stmt.execute("ALTER TABLE invoices ADD COLUMN IF NOT EXISTS customer_phone_snapshot VARCHAR(50)");

					stmt.execute(
							"ALTER TABLE invoice_items ADD COLUMN IF NOT EXISTS cgst_amount DECIMAL(15, 2) DEFAULT 0.00");
					stmt.execute(
							"ALTER TABLE invoice_items ADD COLUMN IF NOT EXISTS sgst_amount DECIMAL(15, 2) DEFAULT 0.00");
					stmt.execute(
							"ALTER TABLE invoice_items ADD COLUMN IF NOT EXISTS igst_amount DECIMAL(15, 2) DEFAULT 0.00");

					stmt.execute(
							"ALTER TABLE sales_returns ADD COLUMN IF NOT EXISTS cgst_amount DECIMAL(15, 2) DEFAULT 0.00");
					stmt.execute(
							"ALTER TABLE sales_returns ADD COLUMN IF NOT EXISTS sgst_amount DECIMAL(15, 2) DEFAULT 0.00");
					stmt.execute(
							"ALTER TABLE sales_returns ADD COLUMN IF NOT EXISTS igst_amount DECIMAL(15, 2) DEFAULT 0.00");

					stmt.execute(
							"ALTER TABLE sales_return_items ADD COLUMN IF NOT EXISTS cgst_amount DECIMAL(15, 2) DEFAULT 0.00");
					stmt.execute(
							"ALTER TABLE sales_return_items ADD COLUMN IF NOT EXISTS sgst_amount DECIMAL(15, 2) DEFAULT 0.00");
					stmt.execute(
							"ALTER TABLE sales_return_items ADD COLUMN IF NOT EXISTS igst_amount DECIMAL(15, 2) DEFAULT 0.00");
				} catch (Exception ignored) {
				}

				// Category 3: Normalize legacy numeric/ordinal representations in notifications
				// table
				try {
					stmt.execute("UPDATE notifications SET category = 'LICENSING' WHERE category = '0'");
					stmt.execute("UPDATE notifications SET category = 'BILLING' WHERE category = '1'");
					stmt.execute("UPDATE notifications SET category = 'INVENTORY' WHERE category = '2'");
					stmt.execute("UPDATE notifications SET category = 'PURCHASE' WHERE category = '3'");
					stmt.execute("UPDATE notifications SET category = 'PLANNER' WHERE category = '4'");
					stmt.execute("UPDATE notifications SET category = 'HR' WHERE category = '5'");
					stmt.execute("UPDATE notifications SET category = 'SYSTEM' WHERE category = '6'");

					stmt.execute("UPDATE notifications SET priority = 'LOW' WHERE priority = '0'");
					stmt.execute("UPDATE notifications SET priority = 'NORMAL' WHERE priority = '1'");
					stmt.execute("UPDATE notifications SET priority = 'HIGH' WHERE priority = '2'");
					stmt.execute("UPDATE notifications SET priority = 'CRITICAL' WHERE priority = '3'");

					stmt.execute("UPDATE notifications SET status = 'UNREAD' WHERE status = '0'");
					stmt.execute("UPDATE notifications SET status = 'READ' WHERE status = '1'");
					stmt.execute("UPDATE notifications SET status = 'SNOOZED' WHERE status = '2'");
					stmt.execute("UPDATE notifications SET status = 'DISMISSED' WHERE status = '3'");
					stmt.execute("UPDATE notifications SET status = 'ACTIONED' WHERE status = '4'");
					stmt.execute("UPDATE notifications SET status = 'EXPIRED' WHERE status = '5'");
				} catch (Exception ignored) {
				}

				// Enforce Required Unique Constraints
				try {
					stmt.execute("UPDATE invoices SET invoice_number = NULL WHERE invoice_number = ''");
					stmt.execute(
							"CREATE UNIQUE INDEX IF NOT EXISTS uq_invoices_firm_invoice_num ON invoices(firm_id, invoice_number)");
				} catch (Exception e) {
					System.err.println("Note: uq_invoices_firm_invoice_num: " + e.getMessage());
				}
				try {
					stmt.execute("UPDATE invoices SET estimate_number = NULL WHERE estimate_number = ''");
					stmt.execute(
							"CREATE UNIQUE INDEX IF NOT EXISTS uq_invoices_firm_est_num ON invoices(firm_id, estimate_number)");
				} catch (Exception e) {
					System.err.println("Note: uq_invoices_firm_est_num: " + e.getMessage());
				}
				try {
					stmt.execute(
							"CREATE UNIQUE INDEX IF NOT EXISTS uq_purchase_orders_firm_po_num ON purchase_orders(firm_id, po_number)");
				} catch (Exception e) {
					System.err.println("Note: uq_purchase_orders_firm_po_num: " + e.getMessage());
				}
				try {
					stmt.execute(
							"CREATE UNIQUE INDEX IF NOT EXISTS uq_sales_returns_firm_return_num ON sales_returns(firm_id, return_number)");
				} catch (Exception e) {
					System.err.println("Note: uq_sales_returns_firm_return_num: " + e.getMessage());
				}

				// Phase 1 & 2: BusinessPartyLink shared Customer + Supplier identity table &
				// unique constraints
				try {
					stmt.execute("CREATE TABLE IF NOT EXISTS business_party_links (" +
							"id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, " +
							"firm_id BIGINT NOT NULL, " +
							"customer_id BIGINT NOT NULL, " +
							"party_id BIGINT NOT NULL, " +
							"linked_at TIMESTAMP NOT NULL, " +
							"linked_by VARCHAR(100), " +
							"notes VARCHAR(500)" +
							")");

					// Drop legacy unconditional unique indexes so multiple historical unlinked rows
					// can exist safely
					try {
						stmt.execute("DROP INDEX IF EXISTS uk_bpl_firm_customer");
					} catch (Exception ignored) {
					}
					try {
						stmt.execute("DROP INDEX IF EXISTS uk_bpl_firm_party");
					} catch (Exception ignored) {
					}

					String[] bplCols = {
							"ALTER TABLE business_party_links ADD COLUMN IF NOT EXISTS status VARCHAR(30) DEFAULT 'ACTIVE'",
							"ALTER TABLE business_party_links ADD COLUMN IF NOT EXISTS customer_role_active BOOLEAN DEFAULT TRUE",
							"ALTER TABLE business_party_links ADD COLUMN IF NOT EXISTS party_role_active BOOLEAN DEFAULT TRUE",
							"ALTER TABLE business_party_links ADD COLUMN IF NOT EXISTS status_updated_at TIMESTAMP",
							"ALTER TABLE business_party_links ADD COLUMN IF NOT EXISTS disabled_reason VARCHAR(300)",
							"ALTER TABLE business_party_links ADD COLUMN IF NOT EXISTS active_customer_id BIGINT",
							"ALTER TABLE business_party_links ADD COLUMN IF NOT EXISTS active_party_id BIGINT",
							"ALTER TABLE business_party_links ADD COLUMN IF NOT EXISTS unlinked_at TIMESTAMP",
							"ALTER TABLE business_party_links ADD COLUMN IF NOT EXISTS unlinked_by VARCHAR(100)",
							"ALTER TABLE business_party_links ADD COLUMN IF NOT EXISTS unlink_reason VARCHAR(500)",
							"ALTER TABLE business_party_links ADD COLUMN IF NOT EXISTS relationship_version INT DEFAULT 1"
					};
					for (String sql : bplCols) {
						try {
							stmt.execute(sql);
						} catch (Exception ignored) {
						}
					}

					// Backfill active columns for existing active links
					try {
						stmt.execute(
								"UPDATE business_party_links SET active_customer_id = customer_id WHERE active_customer_id IS NULL AND (status IS NULL OR status = 'ACTIVE' OR status = 'CUSTOMER_DISABLED' OR status = 'PARTY_DISABLED' OR status = 'BOTH_DISABLED')");
					} catch (Exception ignored) {
					}
					try {
						stmt.execute(
								"UPDATE business_party_links SET active_party_id = party_id WHERE active_party_id IS NULL AND (status IS NULL OR status = 'ACTIVE' OR status = 'CUSTOMER_DISABLED' OR status = 'PARTY_DISABLED' OR status = 'BOTH_DISABLED')");
					} catch (Exception ignored) {
					}
					try {
						stmt.execute(
								"UPDATE business_party_links SET relationship_version = 1 WHERE relationship_version IS NULL");
					} catch (Exception ignored) {
					}

					// Active-only unique indexes enforcing strict 1:1 active relationship while
					// allowing historical unlinked version rows
					try {
						stmt.execute(
								"CREATE UNIQUE INDEX IF NOT EXISTS uk_bpl_firm_act_cust ON business_party_links(firm_id, active_customer_id)");
					} catch (Exception ignored) {
					}
					try {
						stmt.execute(
								"CREATE UNIQUE INDEX IF NOT EXISTS uk_bpl_firm_act_party ON business_party_links(firm_id, active_party_id)");
					} catch (Exception ignored) {
					}
					try {
						stmt.execute(
								"CREATE INDEX IF NOT EXISTS idx_bpl_firm_status ON business_party_links(firm_id, status)");
					} catch (Exception ignored) {
					}
				} catch (Exception e) {
					System.err.println("Note: business_party_links init: " + e.getMessage());
				}

				// Phase 2: Persistent Business Identity Aliases table
				try {
					stmt.execute("CREATE TABLE IF NOT EXISTS business_identity_aliases (" +
							"id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, " +
							"firm_id BIGINT NOT NULL, " +
							"alias_value VARCHAR(255) NOT NULL, " +
							"normalized_value VARCHAR(255) NOT NULL, " +
							"alias_type VARCHAR(50) NOT NULL, " +
							"link_id BIGINT, " +
							"customer_id BIGINT, " +
							"party_id BIGINT, " +
							"owner_role VARCHAR(30), " +
							"active BOOLEAN DEFAULT TRUE NOT NULL, " +
							"created_at TIMESTAMP NOT NULL, " +
							"created_by VARCHAR(100), " +
							"resolution_notes VARCHAR(500)" +
							")");
					stmt.execute(
							"CREATE INDEX IF NOT EXISTS idx_bia_firm_norm ON business_identity_aliases(firm_id, normalized_value)");
					stmt.execute(
							"CREATE INDEX IF NOT EXISTS idx_bia_firm_link ON business_identity_aliases(firm_id, link_id)");
					stmt.execute(
							"CREATE INDEX IF NOT EXISTS idx_bia_firm_cust ON business_identity_aliases(firm_id, customer_id)");
					stmt.execute(
							"CREATE INDEX IF NOT EXISTS idx_bia_firm_party ON business_identity_aliases(firm_id, party_id)");
				} catch (Exception e) {
					System.err.println("Note: business_identity_aliases init: " + e.getMessage());
				}

				// Phase 2: Business Party Link Lifecycle Audit Events table
				try {
					stmt.execute("CREATE TABLE IF NOT EXISTS business_party_link_events (" +
							"id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, " +
							"firm_id BIGINT NOT NULL, " +
							"link_id BIGINT, " +
							"relationship_version INT DEFAULT 1, " +
							"customer_id BIGINT, " +
							"party_id BIGINT, " +
							"action VARCHAR(60) NOT NULL, " +
							"actor VARCHAR(100), " +
							"timestamp TIMESTAMP NOT NULL, " +
							"before_value CLOB, " +
							"after_value CLOB, " +
							"reason VARCHAR(500)" +
							")");
					stmt.execute(
							"CREATE INDEX IF NOT EXISTS idx_bple_firm_link ON business_party_link_events(firm_id, link_id)");
					stmt.execute(
							"CREATE INDEX IF NOT EXISTS idx_bple_firm_time ON business_party_link_events(firm_id, timestamp)");
				} catch (Exception e) {
					System.err.println("Note: business_party_link_events init: " + e.getMessage());
				}

				// Phase 2: Sales Return Historical Customer Snapshot
				try {
					stmt.execute(
							"ALTER TABLE sales_returns ADD COLUMN IF NOT EXISTS customer_name_snapshot VARCHAR(255)");
				} catch (Exception ignored) {
				}

				// Phase 3 & 4: Forecast Sync Job Records Schema Migration (ensuring columns
				// exist for durable sync tracking)
				try {
					stmt.execute("CREATE TABLE IF NOT EXISTS forecast_sync_job_records (" +
							"id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, " +
							"firm_id BIGINT NOT NULL, " +
							"status VARCHAR(30) NOT NULL, " +
							"stage VARCHAR(50), " +
							"stage_text VARCHAR(100), " +
							"progress_percent INT DEFAULT 0, " +
							"invoices_processed INT DEFAULT 0, " +
							"returns_processed INT DEFAULT 0, " +
							"products_aggregated INT DEFAULT 0, " +
							"forecasts_generated INT DEFAULT 0, " +
							"recommendations_generated INT DEFAULT 0, " +
							"duration_ms BIGINT DEFAULT 0, " +
							"message VARCHAR(500), " +
							"error_message VARCHAR(2000), " +
							"started_at TIMESTAMP NOT NULL, " +
							"completed_at TIMESTAMP, " +
							"heartbeat_at TIMESTAMP" +
							")");
					stmt.execute("ALTER TABLE forecast_sync_job_records ADD COLUMN IF NOT EXISTS stage VARCHAR(50)");
					stmt.execute(
							"ALTER TABLE forecast_sync_job_records ADD COLUMN IF NOT EXISTS stage_text VARCHAR(100)");
					stmt.execute(
							"ALTER TABLE forecast_sync_job_records ADD COLUMN IF NOT EXISTS progress_percent INT DEFAULT 0");
					stmt.execute(
							"ALTER TABLE forecast_sync_job_records ADD COLUMN IF NOT EXISTS heartbeat_at TIMESTAMP");
					stmt.execute(
							"ALTER TABLE forecast_sync_job_records ADD COLUMN IF NOT EXISTS error_message VARCHAR(2000)");
					stmt.execute(
							"CREATE INDEX IF NOT EXISTS idx_fcjob_firm_status_time ON forecast_sync_job_records(firm_id, status, completed_at DESC)");
					stmt.execute(
							"CREATE INDEX IF NOT EXISTS idx_fcjob_firm_start_time ON forecast_sync_job_records(firm_id, started_at DESC)");
				} catch (Exception e) {
					System.err.println("Note: forecast_sync_job_records init: " + e.getMessage());
				}

				// Phase 5: Debtors & Collections Management Tables
				try {
					stmt.execute("CREATE TABLE IF NOT EXISTS customer_promises_to_pay (" +
							"id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, " +
							"firm_id BIGINT NOT NULL, " +
							"customer_id BIGINT NOT NULL, " +
							"invoice_id BIGINT, " +
							"promised_amount DECIMAL(15,2) NOT NULL, " +
							"promised_date DATE NOT NULL, " +
							"fulfilled_amount DECIMAL(15,2) DEFAULT 0.00 NOT NULL, " +
							"remaining_amount DECIMAL(15,2) NOT NULL, " +
							"status VARCHAR(30) DEFAULT 'PROMISED' NOT NULL, " +
							"notes VARCHAR(1000), " +
							"created_by VARCHAR(100), " +
							"created_at TIMESTAMP, " +
							"updated_at TIMESTAMP" +
							")");
					stmt.execute(
							"CREATE INDEX IF NOT EXISTS idx_promise_firm_customer ON customer_promises_to_pay(firm_id, customer_id)");
					stmt.execute(
							"CREATE INDEX IF NOT EXISTS idx_promise_firm_status ON customer_promises_to_pay(firm_id, status)");
					stmt.execute(
							"CREATE INDEX IF NOT EXISTS idx_promise_firm_date ON customer_promises_to_pay(firm_id, promised_date)");
				} catch (Exception e) {
					System.err.println("Note: customer_promises_to_pay init: " + e.getMessage());
				}

				try {
					stmt.execute("CREATE TABLE IF NOT EXISTS customer_collection_activities (" +
							"id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, " +
							"firm_id BIGINT NOT NULL, " +
							"customer_id BIGINT NOT NULL, " +
							"invoice_id BIGINT, " +
							"payment_id BIGINT, " +
							"promise_id BIGINT, " +
							"activity_type VARCHAR(50) NOT NULL, " +
							"description VARCHAR(2000), " +
							"performed_by VARCHAR(100), " +
							"created_at TIMESTAMP" +
							")");
					stmt.execute(
							"CREATE INDEX IF NOT EXISTS idx_activity_firm_customer ON customer_collection_activities(firm_id, customer_id)");
					stmt.execute(
							"CREATE INDEX IF NOT EXISTS idx_activity_firm_created ON customer_collection_activities(firm_id, created_at DESC)");
				} catch (Exception e) {
					System.err.println("Note: customer_collection_activities init: " + e.getMessage());
				}

				// Phase 6: Telegram Remote Assistant Tables
				try {
					stmt.execute("CREATE TABLE IF NOT EXISTS telegram_config (" +
							"id BIGINT PRIMARY KEY, " +
							"bot_username VARCHAR(100), " +
							"is_enabled BOOLEAN DEFAULT FALSE NOT NULL, " +
							"polling_timeout_seconds INT DEFAULT 30 NOT NULL, " +
							"last_polling_offset BIGINT DEFAULT 0 NOT NULL, " +
							"circuit_breaker_tripped BOOLEAN DEFAULT FALSE NOT NULL, " +
							"conflict_count INT DEFAULT 0 NOT NULL, " +
							"installation_id VARCHAR(64), " +
							"last_error VARCHAR(1000), " +
							"last_active_at TIMESTAMP, " +
							"created_at TIMESTAMP NOT NULL, " +
							"updated_at TIMESTAMP NOT NULL" +
							")");
					stmt.execute("ALTER TABLE telegram_config ADD COLUMN IF NOT EXISTS last_poll_at TIMESTAMP");
					stmt.execute("ALTER TABLE telegram_config ADD COLUMN IF NOT EXISTS last_update_id BIGINT");
					stmt.execute("ALTER TABLE telegram_config ADD COLUMN IF NOT EXISTS last_processed_at TIMESTAMP");
					stmt.execute("ALTER TABLE telegram_config ADD COLUMN IF NOT EXISTS last_sent_at TIMESTAMP");
					stmt.execute("ALTER TABLE telegram_config ADD COLUMN IF NOT EXISTS circuit_breaker_reason VARCHAR(500)");
					stmt.execute("CREATE TABLE IF NOT EXISTS telegram_authorized_users (" +
							"user_id BIGINT PRIMARY KEY, " +
							"display_name VARCHAR(150), " +
							"username VARCHAR(100), " +
							"status VARCHAR(20) DEFAULT 'ACTIVE' NOT NULL, " +
							"authorized_by VARCHAR(50) DEFAULT 'DESKTOP_OWNER' NOT NULL, " +
							"authorized_at TIMESTAMP NOT NULL, " +
							"last_active_at TIMESTAMP" +
							")");
					stmt.execute("CREATE TABLE IF NOT EXISTS telegram_link_challenges (" +
							"id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, " +
							"challenge_hash VARCHAR(128) NOT NULL UNIQUE, " +
							"status VARCHAR(20) DEFAULT 'PENDING' NOT NULL, " +
							"failed_attempts INT DEFAULT 0 NOT NULL, " +
							"target_user_id BIGINT, " +
							"used_by_user_id BIGINT, " +
							"expires_at TIMESTAMP NOT NULL, " +
							"created_at TIMESTAMP NOT NULL, " +
							"used_at TIMESTAMP" +
							")");
					stmt.execute("ALTER TABLE telegram_link_challenges ADD COLUMN IF NOT EXISTS target_user_id BIGINT");
					stmt.execute(
							"CREATE INDEX IF NOT EXISTS idx_tg_challenge_lookup ON telegram_link_challenges(challenge_hash, status)");
					stmt.execute("CREATE TABLE IF NOT EXISTS telegram_update_inbox (" +
							"update_id BIGINT PRIMARY KEY, " +
							"chat_id BIGINT, " +
							"user_id BIGINT, " +
							"update_type VARCHAR(30), " +
							"payload_json CLOB, " +
							"processing_status VARCHAR(20) DEFAULT 'RECEIVED' NOT NULL, " +
							"attempt_count INT DEFAULT 0 NOT NULL, " +
							"lease_expires_at TIMESTAMP, " +
							"last_error VARCHAR(1000), " +
							"received_at TIMESTAMP NOT NULL, " +
							"processed_at TIMESTAMP" +
							")");
					stmt.execute(
							"CREATE INDEX IF NOT EXISTS idx_tg_inbox_status ON telegram_update_inbox(processing_status, lease_expires_at)");
					stmt.execute("CREATE TABLE IF NOT EXISTS telegram_user_sessions (" +
							"chat_id BIGINT PRIMARY KEY, " +
							"user_id BIGINT NOT NULL, " +
							"active_firm_id BIGINT, " +
							"conversation_state VARCHAR(50) DEFAULT 'IDLE' NOT NULL, " +
							"active_draft_id BIGINT, " +
							"last_activity_at TIMESTAMP NOT NULL" +
							")");
					stmt.execute("CREATE TABLE IF NOT EXISTS telegram_drafts (" +
							"draft_id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, " +
							"document_type VARCHAR(20) DEFAULT 'INVOICE' NOT NULL, " +
							"chat_id BIGINT NOT NULL, " +
							"user_id BIGINT NOT NULL, " +
							"firm_id BIGINT NOT NULL, " +
							"customer_id BIGINT, " +
							"customer_name VARCHAR(255), " +
							"customer_phone VARCHAR(50), " +
							"idempotency_key VARCHAR(100) NOT NULL UNIQUE, " +
							"draft_state VARCHAR(30) DEFAULT 'BUILDING' NOT NULL, " +
							"version INT DEFAULT 1 NOT NULL, " +
							"created_document_id BIGINT, " +
							"created_document_number VARCHAR(100), " +
							"subtotal DECIMAL(15,2) DEFAULT 0.00, " +
							"tax_amount DECIMAL(15,2) DEFAULT 0.00, " +
							"total_amount DECIMAL(15,2) DEFAULT 0.00, " +
							"notes VARCHAR(500), " +
							"expires_at TIMESTAMP NOT NULL, " +
							"created_at TIMESTAMP NOT NULL, " +
							"updated_at TIMESTAMP NOT NULL" +
							")");
					stmt.execute(
							"CREATE INDEX IF NOT EXISTS idx_tg_draft_lookup ON telegram_drafts(chat_id, draft_state)");
					stmt.execute("CREATE TABLE IF NOT EXISTS telegram_draft_items (" +
							"item_id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, " +
							"draft_id BIGINT NOT NULL, " +
							"item_order INT DEFAULT 0 NOT NULL, " +
							"product_id BIGINT, " +
							"item_name VARCHAR(255) NOT NULL, " +
							"variant_details VARCHAR(255), " +
							"unit VARCHAR(50) DEFAULT 'Piece' NOT NULL, " +
							"quantity DECIMAL(12,3) DEFAULT 1.000 NOT NULL, " +
							"unit_rate DECIMAL(15,2) DEFAULT 0.00 NOT NULL, " +
							"discount_amount DECIMAL(15,2) DEFAULT 0.00, " +
							"tax_rate DECIMAL(5,2) DEFAULT 0.00, " +
							"tax_amount DECIMAL(15,2) DEFAULT 0.00, " +
							"line_total DECIMAL(15,2) DEFAULT 0.00 NOT NULL" +
							")");
					stmt.execute("CREATE TABLE IF NOT EXISTS telegram_document_deliveries (" +
							"delivery_id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, " +
							"installation_id VARCHAR(64) NOT NULL, " +
							"user_id BIGINT NOT NULL, " +
							"chat_id BIGINT NOT NULL, " +
							"firm_id BIGINT NOT NULL, " +
							"document_type VARCHAR(30) NOT NULL, " +
							"document_id BIGINT NOT NULL, " +
							"draft_id BIGINT, " +
							"document_number VARCHAR(100), " +
							"delivery_state VARCHAR(20) DEFAULT 'QUEUED' NOT NULL, " +
							"retry_count INT DEFAULT 0 NOT NULL, " +
							"last_error VARCHAR(1000), " +
							"created_at TIMESTAMP NOT NULL, " +
							"completed_at TIMESTAMP" +
							")");
					stmt.execute(
							"CREATE INDEX IF NOT EXISTS idx_tg_delivery_queue ON telegram_document_deliveries(delivery_state, created_at)");
				} catch (Exception e) {
					System.err.println("Note: telegram tables init: " + e.getMessage());
				}

				// Unit of Work (UoW) Ledger Table (additive migration preserving existing H2 data)
				try {
					stmt.execute("CREATE TABLE IF NOT EXISTS uow_events (" +
							"id BIGINT AUTO_INCREMENT PRIMARY KEY, " +
							"idempotency_key VARCHAR(160) NOT NULL UNIQUE, " +
							"firm_id BIGINT, " +
							"employee_id BIGINT, " +
							"operation_type VARCHAR(60) NOT NULL, " +
							"entity_type VARCHAR(60), " +
							"entity_id VARCHAR(80), " +
							"correlation_id VARCHAR(80), " +
							"source_mode VARCHAR(20) DEFAULT 'TRACKED' NOT NULL, " +
							"occurred_at TIMESTAMP NOT NULL" +
							")");
					stmt.execute("CREATE INDEX IF NOT EXISTS idx_uow_firm_occurred ON uow_events(firm_id, occurred_at)");
					stmt.execute("CREATE INDEX IF NOT EXISTS idx_uow_occurred ON uow_events(occurred_at)");
					stmt.execute("CREATE INDEX IF NOT EXISTS idx_uow_op_occurred ON uow_events(operation_type, occurred_at)");
				} catch (Exception e) {
					System.err.println("Note: uow_events init: " + e.getMessage());
				}
			} catch (Exception e) {
				System.err.println("Database schema migration notice: " + e.getMessage());
			}
		};
	}
}
