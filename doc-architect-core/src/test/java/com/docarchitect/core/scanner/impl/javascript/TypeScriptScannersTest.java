package com.docarchitect.core.scanner.impl.javascript;

import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScannerTestBase;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for the NestJS, Next.js, Prisma and TypeScript entity scanners.
 */
class TypeScriptScannersTest extends ScannerTestBase {

    private static List<String> routes(ScanResult result) {
        return result.apiEndpoints().stream().map(endpoint -> endpoint.method() + " " + endpoint.path()).toList();
    }

    private static List<String> tables(ScanResult result) {
        return result.dataEntities().stream().map(table -> table.name() + " [" + table.primaryKey() + "] "
            + String.join(", ", table.fields().stream()
                .map(field -> field.name() + ":" + field.dataType() + (field.nullable() ? "?" : "")).toList())).toList();
    }

    private static List<String> keys(ScanResult result) {
        return result.relationships().stream().map(Relationship::description).toList();
    }

    @Test
    void nest_withPrefixAndDecorators_returnsFullPaths() throws IOException {
        createFile("server/src/main.ts", "async function bootstrap() { app.setGlobalPrefix('api'); }");
        createFile("server/src/albums/album.controller.ts", """
            @Controller('albums')
            export class AlbumController {
              @Get()
              @Authenticated({ permission: Permission.AlbumRead })
              list(): Promise<Album[]> {}
              // @Get('old')
              @Delete([':id', ':id/all'])
              async remove(@Param() { id }: IdDto) {}
            }
            @Controller({ path: "/v2/hooks", version: VERSIONS })
            export class HookController {
              @All("any") run() {}
            }
            """);

        ScanResult result = new NestApiScanner().scan(context);

        assertThat(routes(result)).containsExactly("GET /api/albums", "DELETE /api/albums/:id", "DELETE /api/albums/:id/all",
            "* /api/v2/hooks/any");
        assertThat(result.apiEndpoints()).extracting(ApiEndpoint::description)
            .contains("AlbumController.list", "AlbumController.remove", "HookController.run");
    }

    @Test
    void next_withBothRouters_usesThePathOfTheFile() throws IOException {
        createFile("web/app/(shop)/api/users/[id]/route.ts", """
            export async function GET() {}
            const handler = () => {};
            export { handler as POST };
            """);
        createFile("web/pages/api/book/index.ts", "export default function handler(req) { if (req.method !== 'POST') return; }");
        createFile("web/pages/api/health.ts", "export default () => {}");
        createFile("web/pages/api/helper.ts", "export const a = 1;");

        assertThat(routes(new NextApiScanner().scan(context))).containsExactlyInAnyOrder(
            "GET /api/users/[id]", "POST /api/users/[id]", "POST /api/book", "* /api/health");
    }

    @Test
    void prisma_withRelations_returnsTables() throws IOException {
        createFile("prisma/schema.prisma", """
            enum Role { ADMIN }
            model User {
              id    Int     @id @default(autoincrement())
              email String? @map("mail") // comment
              role  Role
              posts Post[]
            }
            model Post {
              userId Int
              slug   String
              user   User @relation(fields: [userId], references: [id])
              @@id([userId, slug])
              @@map("posts")
            }
            """);

        ScanResult result = new PrismaSchemaScanner().scan(context);

        assertThat(tables(result)).containsExactly("User [id] id:Int, mail:String?, role:Role",
            "posts [userId, slug] userId:Int, slug:String");
        assertThat(keys(result)).containsExactly("Foreign key: posts.userId -> User");
    }

    @Test
    void entities_withDecoratorsAndDrizzle_returnsTables() throws IOException {
        createFile("src/user.entity.ts", """
            @Entity({ name: 'users' })
            export class User {
              @PrimaryGeneratedColumn('uuid')
              id!: string;
              @Column({ nullable: true })
              @Index()
              name: string;
              @OneToMany(() => Album, (album) => album.owner)
              albums: Album[];
            }
            """);
        createFile("src/album.entity.ts", """
            @Table('albums')
            export class Album {
              @PrimaryColumn() id: string;
              @ForeignKeyColumn(() => User, { onDelete: 'CASCADE' })
              ownerId!: string | null;
            }
            @Table()
            class NoColumns { name: string; }
            """);
        createFile("src/schema.ts", """
            import { pgTable, serial, integer } from 'drizzle-orm/pg-core';
            export const teams = pgTable('teams', { id: serial('id').primaryKey() });
            export const members = pgTable('team_members', {
              teamId: integer('team_id').notNull().references(() => teams.id),
              note: text(),
            });
            """);

        ScanResult result = new TypeScriptEntityScanner().scan(context);

        assertThat(tables(result)).containsExactlyInAnyOrder("users [id] id:string, name:string?",
            "albums [id] id:string, ownerId:string | null?", "teams [id] id:serial", "team_members [null] team_id:integer, note:text?");
        assertThat(keys(result)).containsExactlyInAnyOrder("Foreign key: albums.ownerId -> users",
            "Foreign key: team_members.team_id -> teams");
    }

    @Test
    void nest_withVersions_addsThemToThePaths() throws IOException {
        createFile("api/main.ts", """
            app.enableVersioning({ defaultVersion: '1', type: VersioningType.URI });
            app.setGlobalPrefix('api', { exclude: ['sitemap.xml', `.well-known{/*rest}`, { path: 'health', method: RequestMethod.GET }] });
            """);
        createFile("api/config.ts", "export const MCP_ENDPOINT = '/mcp';");
        createFile("api/app.controller.ts", """
            @Controller('orders')
            export class OrderController {
              @Get() list() {}
              @Get(':id') @Version('2') show() {}
              @Version(['2', '3'])
              @Post()
              create() {}
            }
            @Controller({ path: 'tags', version: '4' })
            export class TagController { @Get() list() {} }
            @Controller()
            export class RootController {
              @Get('sitemap.xml') @Version(VERSION_NEUTRAL) map() {}
              @Get('.well-known/oauth') @Version(VERSION_NEUTRAL) oauth() {}
              @Get('health') @Version(VERSION_NEUTRAL) health() {}
              @Post(`${MCP_ENDPOINT}/call`) @Version(VERSION_NEUTRAL) call() {}
            }
            """);

        assertThat(routes(new NestApiScanner().scan(context))).containsExactlyInAnyOrder("GET /api/v1/orders", "GET /api/v2/orders/:id",
            "POST /api/v2/orders", "POST /api/v3/orders", "GET /api/v4/tags", "GET /sitemap.xml", "GET /.well-known/oauth",
            "GET /health", "POST /api/mcp/call");
    }

    @Test
    void nest_withVersionsInAHeader_keepsThePaths() throws IOException {
        createFile("main.ts", "app.enableVersioning({ type: VersioningType.HEADER, header: 'v', defaultVersion: '1' });");
        createFile("a.controller.ts", "@Controller('a') export class A { @Get() @Version('2') get() {} }");

        assertThat(routes(new NestApiScanner().scan(context))).containsExactly("GET /a");
    }

    @Test
    void nest_withControllersInAnExpressRouter_addsItsPath() throws IOException {
        createFile("live/env.ts", "const schema = z.object({ BASE_PATH: z.string().default(\"/live\"), PORT: z.string().default(\"3000\") });");
        createFile("live/server.ts", """
            this.app.use(env.BASE_PATH, this.router);
            CONTROLLERS.forEach((controller) => registerController(this.router, controller, []));
            """);
        createFile("live/health.ts", "@Controller(\"/health\") export class Health { @Get(\"/\") check() {} }");

        assertThat(routes(new NestApiScanner().scan(context))).containsExactly("GET /live/health");
    }

    @Test
    void mongo_withDriver_returnsCollections() throws IOException {
        createFile("user/server.js", """
            const { MongoClient } = require('mongodb');
            users = db.collection('users');
            orders = db.collection<Order>("orders");
            again = db.collection('users');
            // db.collection('old')
            """);
        createFile("user/test/server.js", "require('mongodb'); db.collection('fixtures');");
        createFile("other.js", "gallery.collection('photos');");

        MongoCollectionScanner scanner = new MongoCollectionScanner();

        assertThat(scanner.appliesTo(context)).isTrue();
        assertThat(tables(scanner.scan(context))).containsExactly("users [null] ", "orders [null] ");
    }
}
