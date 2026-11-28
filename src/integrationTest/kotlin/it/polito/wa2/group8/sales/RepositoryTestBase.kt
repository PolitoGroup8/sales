package it.polito.wa2.group8.sales

import org.springframework.transaction.annotation.Transactional

/**
 * Base for repository tests: full Spring context on a real Postgres instance.
 * Each test runs in a transaction and is rolled back.
 */
@Transactional
abstract class RepositoryTestBase : IntegrationTestBase()
