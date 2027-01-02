package com.docarchitect.core.scanner.impl.php;

import com.docarchitect.core.scanner.DeploymentFacts;
import com.docarchitect.core.scanner.DeploymentFacts.Process;
import com.docarchitect.core.scanner.ScannerTestBase;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for {@link LaravelDeploymentScanner}.
 */
class LaravelDeploymentScannerTest extends ScannerTestBase {

    private final LaravelDeploymentScanner scanner = new LaravelDeploymentScanner();

    private void config(String name, String entries) throws IOException {
        createFile("shop/config/" + name + ".php", "<?php\n\nuse X;\n$a = ['b' => 1];\nreturn [\n" + entries + "\n];\n");
    }

    private DeploymentFacts scan() throws IOException {
        createFile("shop/artisan", "#!/usr/bin/env php\n<?php define('LARAVEL_START', microtime(true));");
        return scanner.scan(context).deployment();
    }

    private static List<String> resources(DeploymentFacts facts) {
        return facts.resources().stream().map(resource -> resource.type() + " " + resource.name() + " " + resource.technology()).toList();
    }

    @Test
    void scan_withSeveralConnections_findsUsedServers() throws IOException {
        config("database", """
            'default' => env('DB_CONNECTION', 'sqlite'), // the "default"
            /* 'old' => [ */
            'connections' => [
                'sqlite' => ['driver' => 'sqlite'],
                'mysql' => ['driver' => 'mysql', 'host' => env('DB_HOST', '127.0.0.1'),
                    'options' => extension_loaded('pdo_mysql') ? array_filter([PDO::X => env('CA')], fn ($v) => $v !== null) : []],
                'pgsql' => ['driver' => 'pgsql', 'host' => env('DB_HOST')],
                'sqlsrv' => ['driver' => 'sqlsrv', 'host' => env('ERP_HOST')],
                'reports' => ['driver' => 'mysql', 'host' => env('REPORTS_HOST', env('DB_HOST'))],
                'reports_backup' => ['driver' => 'mysql', 'host' => env('REPORTS_HOST', env('DB_HOST'))],
                'archive' => ['driver' => 'mysql', 'host' => env('DB_HOST', '127.0.0.1')],
                'events' => ['driver' => 'mongodb', 'dsn' => $uri],
                'testing' => ['driver' => 'pgsql', 'host' => 'x'],
            ],""");
        createFile("shop/.env.example", "APP_URL=http://localhost\nDB_CONNECTION=mysql\n");
        createFile("shop/.env", "DB_CONNECTION=pgsql\n");
        createFile("shop/app/Models/Order.php", "<?php class Order { protected $connection = 'sqlsrv'; }");

        DeploymentFacts facts = scan();

        assertThat(scanner.appliesTo(context)).isTrue();
        assertThat(facts.resources()).allMatch(resource -> resource.directory().equals("shop"));
        assertThat(resources(facts)).containsExactly("DATABASE null MySQL", "DATABASE sqlsrv SQL Server",
            "DATABASE reports MySQL", "DATABASE events MongoDB");
        assertThat(facts.processes()).isEmpty();
    }

    @Test
    void scan_withDriversAndDisks_findsServers() throws IOException {
        config("cache", "'default' => env('CACHE_STORE', 'memcached'),");
        config("queue", "'default' => env('QUEUE_CONNECTION', 'sqs'),");
        config("mail", "'default' => env('MAIL_MAILER', 'postmark'),");
        config("filesystems", """
            'disks' => [
                's3' => ['driver' => 's3'],
                'uploads' => ['driver' => 's3', 'bucket' => env('BUCKET')],
                'bank' => ['driver' => env('BANK_DRIVER', 'sftp'), 'host' => env('BANK_HOST')],
                'bank-archive' => ['driver' => 'sftp', 'host' => env('BANK_HOST')],
            ],""");
        createFile("shop/.env_example", "BANK_DRIVER=local\nSESSION_DRIVER=redis\n");

        assertThat(resources(scan())).containsExactly("CACHE null Memcached", "CACHE null Redis", "MESSAGE_BROKER null Amazon SQS",
            "EXTERNAL Postmark null", "EXTERNAL Amazon S3 null", "EXTERNAL bank SFTP");
    }

    @Test
    void scan_withAddresses_findsExternalSystems() throws IOException {
        config("payments", "'base_url' => env('PAYMENTS_URL', 'https://api.acme-pay.com/v1'), 'success_url' => 'https://other.org/ok',");
        config("crm", "'url' => env('CRM_URL'), 'timeout' => 5,");
        config("local", "'url' => env('APP_URL').'/x', 'host' => env('APP_HOST'),");
        config("services", """
            'mailgun' => ['endpoint' => env('MAILGUN_ENDPOINT', 'api.mailgun.net')],
            'stock_check' => ['url' => env('STOCK_URL', 'http://stock.test')],
            'github' => ['client_id' => env('ID'), 'redirect' => 'https://shop.com/callback'],""");
        createFile("shop/.env.example", "APP_URL=https://www.shop.com\nMAIL_FROM_ADDRESS=\"hello@shop-mail.com\"");
        createFile("shop/app/Rates.php", """
            <?php
            // Http::get('https://old.com');
            Http::get('https://rates.bank.co.uk/daily'); Http::get("https://api.shop.com/me"); $a = 'https://www.shop-mail.com';
            $html = "<a href='https://page.com'>"; $logo = 'https://cdn.net/logo.png'; $ns = 'http://www.w3.org/2001/XMLSchema';
            """);
        createFile("shop/app/Text.php", "<?php $help = 'https://manual.com';");
        createFile("shop/tests/RatesTest.php", "<?php Http::get('https://tests.com');");

        assertThat(resources(scan())).containsExactly("EXTERNAL acme-pay.com null", "EXTERNAL bank.co.uk null", "EXTERNAL crm null",
            "EXTERNAL Mailgun null", "EXTERNAL stock_check null");
    }

    @Test
    void scan_withReturnPages_leavesOutTheOwnDomain() throws IOException {
        config("login", "'redirect_uri' => 'https://login.shop.dk/callback',");
        createFile("shop/app/Signature.php", """
            <?php
            // failUrl: 'https://signing.com/old'
            $signing->start(failUrl: "https://app.shop-one.dk/failed/$id", 'successUrl' => 'https://app.shop-two.dk/ok');
            """);
        createFile("shop/app/Report.php", """
            <?php
            Http::get('https://api.signing.com'); $links = ['https://shop-one.dk/a', 'https://shop-two.dk/b', 'https://www.shop.dk/c'];
            """);

        assertThat(resources(scan())).containsExactly("EXTERNAL signing.com null");
    }

    @Test
    void scan_withHorizonScheduleAndReverb_findsProcesses() throws IOException {
        config("horizon", "'use' => 'default',");
        config("reverb", "'default' => 'reverb',");
        createFile("shop/routes/console.php", "<?php Schedule::command('x')->daily();");

        DeploymentFacts facts = scan();

        assertThat(resources(facts)).containsExactly("CACHE null Redis");
        assertThat(facts.processes()).containsExactly(new Process("shop", "queue workers", "Laravel Horizon", false),
            new Process("shop", "scheduler", "Laravel", false), new Process("shop", "websocket server", "Laravel Reverb", true));
    }

    @Test
    void scan_withQueuedJobs_needsAQueue() throws IOException {
        createFile("shop/app/Jobs/Send.php", "<?php class Send implements ShouldQueue {}");
        createFile("shop/app/Console/Kernel.php", "<?php // $schedule->command('inspire');");
        createFile("shop/.env.example", "QUEUE_CONNECTION=sync");
        assertThat(scan().processes()).isEmpty();

        createFile("shop/.env.example", "QUEUE_CONNECTION=database");
        assertThat(scan().processes()).extracting(Process::name).containsExactly("queue workers");
    }

    @Test
    void scan_withSeveralApplications_keepsThemApart() throws IOException {
        config("crm", "'url' => env('CRM_URL'),");
        createFile("artisan", "<?php");
        createFile("config/erp.php", "<?php return ['url' => env('ERP_URL')];");
        createFile("vendor/x/artisan", "<?php");

        assertThat(scan().resources()).extracting(resource -> resource.directory() + " " + resource.name())
            .containsExactly(". erp", "shop crm");
    }
}
