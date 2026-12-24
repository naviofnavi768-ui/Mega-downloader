package app.megadownloader.core.link

import app.megadownloader.core.settings.ElcAccount

/** 텍스트에서 찾은 항목을 바로 받을 수 있는 링크로 바꾼다. 컨테이너는 풀어서 안의 링크를 꺼낸다. */
class LinkResolver(
    private val containers: ContainerClient,
    private val accounts: () -> List<ElcAccount>,
) {
    data class Result(
        val links: List<MegaLink> = emptyList(),
        /** 비밀번호를 물어봐야 하는 링크. [ProtectedLink.unlock]에 넘긴다. */
        val locked: List<ParsedLink.Protected> = emptyList(),
        /** 열지 못한 컨테이너마다 그 까닭 하나. */
        val failures: List<ContainerException> = emptyList(),
    ) {
        val isEmpty: Boolean get() = links.isEmpty() && locked.isEmpty() && failures.isEmpty()
    }

    suspend fun resolve(text: String): Result = resolve(LinkParser.extract(text))

    suspend fun resolve(found: List<ParsedLink>): Result {
        val links = ArrayList<MegaLink>()
        val failures = ArrayList<ContainerException>()
        for (item in found) {
            when (item) {
                is ParsedLink.Mega -> links += item.link
                is ParsedLink.Protected -> Unit
                is ParsedLink.Elc -> try {
                    links += containers.openElc(item.payload, accounts())
                } catch (e: ContainerException) {
                    failures += e
                }
            }
        }
        return Result(
            links = links.distinctBy { it.identity },
            locked = found.filterIsInstance<ParsedLink.Protected>(),
            failures = failures,
        )
    }
}
